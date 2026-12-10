package net.sakurain.mc.easytp.util;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The single thread that is allowed to talk to SQLite on behalf of gameplay code.
 *
 * <p>One thread, not a pool: the plugin shares one JDBC connection and serialises statements with a
 * lock, so a second thread would only queue up behind that lock while also contending for it. One
 * worker keeps the ordering of a player's operations (set, then rename, then delete) trivially
 * correct, which matters far more than parallelism on a workload measured in single-digit
 * milliseconds.</p>
 *
 * <p>Callers hand over a task and receive results on the thread that owns whatever they want to
 * touch — never from this thread, because touching a player or an inventory from here is illegal on
 * Folia.</p>
 */
public final class DbExecutor {

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    private final ScheduledExecutorService executor;
    private final java.util.logging.Logger logger;
    private volatile boolean closed;

    public DbExecutor(@NotNull Plugin plugin) {
        this.logger = plugin.getLogger();
        // A named daemon thread makes a thread dump readable and keeps a stuck query from holding
        // the JVM open after /stop.
        this.executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "EasyTP-DB-" + THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Queue a database task. Tasks run in submission order on the single worker.
     *
     * <p>A task that throws is logged and discarded: one failed query must not kill the worker for
     * every later operation.</p>
     *
     * @param task the work to run
     */
    public void execute(@NotNull Runnable task) {
        if (closed) {
            return;
        }
        executor.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                // The caller already reports user-visible failures; this is the last-resort guard.
                logger.log(java.util.logging.Level.SEVERE, ConsoleLog.format("storage.db-task-failed"), e);
            }
        });
    }

    /**
     * Queue a task to run after the given delay.
     *
     * @param task  the work to run
     * @param delay the delay
     * @param unit  the delay unit
     * @return the scheduled future, or null once the executor is closed
     */
    public ScheduledFuture<?> schedule(@NotNull Runnable task, long delay, @NotNull TimeUnit unit) {
        if (closed) {
            return null;
        }
        return executor.schedule(task, delay, unit);
    }

    /**
     * Stop accepting work and release the worker thread.
     *
     * <p>Pending tasks still run: the shutdown lets the worker drain, because dropping a queued
     * write on the way down is exactly the kind of data loss this class exists to prevent.</p>
     */
    public void shutdown() {
        closed = true;
        executor.shutdown();
    }

    /**
     * Wait for queued work to finish, then stop. Used from {@code onDisable} so the last writes land
     * before the connection is closed.
     *
     * @param timeoutMillis how long to wait
     * @return true if the worker drained in time
     */
    public boolean awaitTermination(long timeoutMillis) {
        closed = true;
        executor.shutdown();
        try {
            return executor.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
