package net.sakurain.mc.easytp.rtp;

import com.sun.management.OperatingSystemMXBean;
import net.sakurain.mc.easytp.util.ConsoleLog;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Measurement of one player-initiated random teleport, written to the server console as a single
 * {@code [RTP-PERF]} line when the request finishes.
 *
 * <p>Two durations are reported, because they answer different questions:</p>
 * <ul>
 *   <li>{@code search} — from the moment the command was accepted until a safe location was found.
 *       This is the part the plugin controls (pool hit, chunk load, queue wait).</li>
 *   <li>{@code total} — from the command until the player actually arrived, so it also includes the
 *       configured countdown delay. It matches what the player waited through.</li>
 * </ul>
 *
 * <p>The resource figures describe the server, not a single thread: chunk loading and terrain
 * generation run on the chunk system's worker pool, so there is no meaningful per-request thread to
 * attribute them to. {@code cpu} is the process CPU time consumed between start and finish and
 * {@code cpuLoad} the process CPU load sampled at the end; both are process-wide.</p>
 *
 * <p>All sampling is skipped entirely when {@code rtp.performance-report.enabled} is false: the
 * caller only creates a report behind that check, so a disabled report costs nothing beyond one
 * config lookup.</p>
 *
 * <p>Reporting must never affect the teleport: every metric is read defensively and the whole
 * completion path is wrapped, so a metric that is unavailable on a given server (or a logger that
 * misbehaves) degrades to {@code n/a} instead of throwing into the player's teleport callback.</p>
 */
public final class RtpPerformanceReport {

    private static final double NANOS_PER_MILLI = 1_000_000.0;
    private static final double BYTES_PER_MEGABYTE = 1024.0 * 1024.0;

    /**
     * Below this wall-clock window the CPU-time share is meaningless (the process counter covers
     * every server thread), so only the consumed time is reported.
     */
    private static final long MIN_SHARE_WINDOW_NANOS = 250L * 1_000_000L;

    /**
     * HotSpot's bean, which exposes process CPU time and load. It is part of the JDK's supported
     * {@code jdk.management} API, but detect it defensively so an alternative JVM degrades to
     * {@code n/a} instead of failing the teleport.
     */
    private static final OperatingSystemMXBean OS_BEAN = detectOperatingSystemBean();

    private final Logger logger;
    private final String playerName;
    private final String worldName;
    private final long startedAt;
    private final long startedCpuTime;
    private final long startedHeapUsed;
    private final long maxHeap;
    private final AtomicBoolean finished = new AtomicBoolean();

    private volatile long locationFoundAt = -1L;

    private RtpPerformanceReport(@NotNull Logger logger, @NotNull String playerName, @NotNull String worldName) {
        this.logger = logger;
        this.playerName = playerName;
        this.worldName = worldName;
        this.startedAt = System.nanoTime();
        this.startedCpuTime = OS_BEAN == null ? -1L : OS_BEAN.getProcessCpuTime();
        Runtime runtime = Runtime.getRuntime();
        this.startedHeapUsed = runtime.totalMemory() - runtime.freeMemory();
        this.maxHeap = runtime.maxMemory();
    }

    /**
     * Begin measuring a request. The caller is responsible for the configuration switch.
     *
     * @param logger     the plugin logger the report is written to
     * @param playerName the requesting player's name
     * @param worldName  the world the request started in
     * @return a new report
     */
    @NotNull
    public static RtpPerformanceReport start(@NotNull Logger logger, @NotNull String playerName,
                                              @NotNull String worldName) {
        return new RtpPerformanceReport(logger, playerName, worldName);
    }

    /**
     * Record when a safe destination was handed over. Called at most once; a failed request never
     * reaches this point and reports {@code search=n/a}.
     */
    public void locationFound() {
        if (locationFoundAt < 0L) {
            locationFoundAt = System.nanoTime();
        }
    }

    /**
     * Write the report. Safe to call from any thread and idempotent: only the first call produces a
     * line, so a cancellation racing a completion cannot log the same request twice.
     *
     * @param result   {@code success}, {@code failed} or {@code cancelled}
     * @param delivery the delivered location and its source, or {@code null} when nothing was sent
     */
    public void finish(@NotNull String result, @Nullable RtpEngine.Delivery delivery) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            logger.info(buildLine(result, delivery));
        } catch (RuntimeException e) {
            // A performance line is diagnostic only; never let it fail the teleport that triggered it.
            ConsoleLog.warn("teleport.report-failed", e);
        }
    }

    @NotNull
    private String buildLine(@NotNull String result, @Nullable RtpEngine.Delivery delivery) {
        long now = System.nanoTime();
        long totalNanos = now - startedAt;
        long searchNanos = locationFoundAt < 0L ? -1L : locationFoundAt - startedAt;

        Runtime runtime = Runtime.getRuntime();
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        long heapDelta = heapUsed - startedHeapUsed;

        return String.format(Locale.ROOT,
                "[RTP-PERF] player=%s world=%s result=%s source=%s dest=%s search=%s total=%s"
                        + " cpu=%s cpuLoad=%s heap=%dMB/%dMB(delta=%+dMB)"
                        + " tps=%s mspt=%s online=%d",
                playerName,
                worldName,
                result,
                delivery == null ? "-" : delivery.source().name().toLowerCase(Locale.ROOT),
                describe(delivery),
                duration(searchNanos),
                duration(totalNanos),
                describeCpu(totalNanos),
                describeCpuLoad(),
                Math.round(heapUsed / BYTES_PER_MEGABYTE),
                Math.round(maxHeap / BYTES_PER_MEGABYTE),
                Math.round(heapDelta / BYTES_PER_MEGABYTE),
                describeTps(),
                describeMspt(),
                onlinePlayers());
    }

    @NotNull
    private String describe(@Nullable RtpEngine.Delivery delivery) {
        if (delivery == null) {
            return "-";
        }
        Location location = delivery.location();
        String world = location.getWorld() == null ? worldName : location.getWorld().getName();
        return String.format(Locale.ROOT, "%s[%.1f, %.1f, %.1f]",
                world, location.getX(), location.getY(), location.getZ());
    }

    /**
     * Render a CPU time as "time consumed (share of the wall-clock window)" so a slow request can be
     * told apart from a request that merely waited.
     *
     * <p>Reported as {@code n/a} for very short windows: the process CPU counter covers every
     * server thread, so over a few dozen milliseconds the delta is dominated by unrelated work and
     * says nothing about this teleport.</p>
     */
    @NotNull
    private String describeCpu(long totalNanos) {
        long cpuTime = OS_BEAN == null ? -1L : OS_BEAN.getProcessCpuTime();
        if (cpuTime < 0L || startedCpuTime < 0L || totalNanos < MIN_SHARE_WINDOW_NANOS) {
            return "n/a";
        }
        long consumed = Math.max(0L, cpuTime - startedCpuTime);
        double share = (consumed * 100.0 / totalNanos);
        return String.format(Locale.ROOT, "%s(%.1f%% of wall)", duration(consumed), share);
    }

    @NotNull
    private String describeCpuLoad() {
        double load = OS_BEAN == null ? -1.0 : OS_BEAN.getProcessCpuLoad();
        if (load < 0.0) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%.1f%%", load * 100.0);
    }

    @NotNull
    private String describeTps() {
        double[] tps = readTps();
        if (tps == null || tps.length == 0) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%.2f/%.2f/%.2f", at(tps, 0), at(tps, 1), at(tps, 2));
    }

    @NotNull
    private String describeMspt() {
        double mspt = readMspt();
        return mspt < 0.0 ? "n/a" : String.format(Locale.ROOT, "%.1fms", mspt);
    }

    private static double at(double[] tps, int index) {
        return index >= tps.length ? 0.0 : tps[index];
    }

    @Nullable
    private static double[] readTps() {
        try {
            return Bukkit.getTPS();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double readMspt() {
        try {
            return Bukkit.getAverageTickTime();
        } catch (RuntimeException e) {
            return -1.0;
        }
    }

    private static int onlinePlayers() {
        try {
            return Bukkit.getOnlinePlayers().size();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    @NotNull
    private static String duration(long nanos) {
        if (nanos < 0L) {
            return "n/a";
        }
        if (nanos < 1_000_000L) {
            return String.format(Locale.ROOT, "%.0fus", nanos / 1_000.0);
        }
        double millis = nanos / NANOS_PER_MILLI;
        if (millis < 1000.0) {
            return String.format(Locale.ROOT, "%.1fms", millis);
        }
        return String.format(Locale.ROOT, "%.2fs", millis / 1000.0);
    }

    @Nullable
    private static OperatingSystemMXBean detectOperatingSystemBean() {
        java.lang.management.OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        return bean instanceof OperatingSystemMXBean ? (OperatingSystemMXBean) bean : null;
    }
}
