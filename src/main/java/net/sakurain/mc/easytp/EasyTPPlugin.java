package net.sakurain.mc.easytp;

import net.sakurain.mc.easytp.command.*;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.economy.EconomyBridgeFactory;
import net.sakurain.mc.easytp.economy.SwappableEconomyBridge;
import net.sakurain.mc.easytp.gui.GuiListener;
import net.sakurain.mc.easytp.gui.LandmarkBlacklistGui;
import net.sakurain.mc.easytp.gui.LandmarkEditGui;
import net.sakurain.mc.easytp.gui.LandmarkGuiListener;
import net.sakurain.mc.easytp.gui.LandmarkHelpGui;
import net.sakurain.mc.easytp.gui.LandmarkListGui;
import net.sakurain.mc.easytp.integration.ClaimGuard;
import net.sakurain.mc.easytp.integration.ClaimGuardFactory;
import net.sakurain.mc.easytp.listener.EconomyHookListener;
import net.sakurain.mc.easytp.listener.PlayerListener;
import net.sakurain.mc.easytp.manager.CtpManager;
import net.sakurain.mc.easytp.manager.EssentialsMigrationManager;
import net.sakurain.mc.easytp.manager.HomeSlotManager;
import net.sakurain.mc.easytp.manager.HubManager;
import net.sakurain.mc.easytp.manager.LandmarkManager;
import net.sakurain.mc.easytp.manager.SpawnManager;
import net.sakurain.mc.easytp.manager.TeleportManager;
import net.sakurain.mc.easytp.rtp.RtpEngine;
import net.sakurain.mc.easytp.rtp.scheduler.RtpScheduler;
import net.sakurain.mc.easytp.storage.DatabaseManager;
import net.sakurain.mc.easytp.storage.HomeSlotRepository;
import net.sakurain.mc.easytp.storage.LandmarkBlacklistRepository;
import net.sakurain.mc.easytp.storage.LandmarkHeatRepository;
import net.sakurain.mc.easytp.storage.LandmarkRepository;
import net.sakurain.mc.easytp.storage.MetaRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.DebugLog;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * EasyTP plugin main class.
 */
public class EasyTPPlugin extends JavaPlugin {

    private static EasyTPPlugin instance;
    private DatabaseManager databaseManager;
    private DbExecutor dbExecutor;
    private ClaimGuard claimGuard;
    private RtpScheduler rtpScheduler;
    private RtpEngine rtpEngine;
    private TeleportManager teleportManager;
    private HubManager hubManager;
    private SpawnManager spawnManager;
    private EssentialsMigrationManager migrationManager;
    private GuiListener guiListener;
    private SwappableEconomyBridge economy;
    private volatile int economyResolutionCount;
    private volatile String economyResolutionTrigger = "startup";
    private HomeSlotManager homeSlotManager;
    private LandmarkManager landmarkManager;
    private CtpManager ctpManager;
    private LandmarkGuiListener landmarkGuiListener;

    // Snapshot of the settings read only during onEnable, used to report them after a reload.
    private final Map<String, Boolean> startupCommandClassState = new HashMap<>();
    private String startupDatabaseFile;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        reloadConfig();
        migrateLegacyConfig();

        String locale = getConfig().getString("language", "en");
        // Console text first: MessageUtil reports its own problems through ConsoleLog, so the
        // templates have to be in place before it runs.
        ConsoleLog.load(this, locale);
        MessageUtil.load(this, locale);
        // Initialised before the managers so their first log lines already honour the setting.
        DebugLog.init(this);
        snapshotStartupOnlySettings();

        this.databaseManager = new DatabaseManager(this);
        this.databaseManager.initialize();
        // One worker owns every SQLite statement issued by gameplay code. Created after the schema
        // exists, so a queued task can never arrive before the table does.
        this.dbExecutor = new DbExecutor(this);

        // Bound before the managers, because both of them consult it on their first use. When
        // GriefPrevention is absent this is the no-op guard and nothing below changes behaviour.
        this.claimGuard = ClaimGuardFactory.create(this);

        // The economy backend is resolved at enable and wrapped in a swappable bridge: Vault 2.x
        // lets the real economy plugin register its service after EasyTP has already enabled, so
        // resolving once would leave AUTO stuck on EasyEconomy's table (or Vault's fallback) for the
        // rest of the session. Managers hold the wrapper, so a later swap reaches every caller.
        this.economy = new SwappableEconomyBridge(EconomyBridgeFactory.create(this));
        this.economyResolutionCount = 1;

        this.homeSlotManager = new HomeSlotManager(this, new HomeSlotRepository(databaseManager),
                dbExecutor, economy);
        this.homeSlotManager.reload();

        this.rtpScheduler = RtpScheduler.create(this);
        this.rtpEngine = new RtpEngine(this, databaseManager, rtpScheduler, claimGuard);
        this.teleportManager = new TeleportManager(this, databaseManager, rtpEngine, dbExecutor,
                claimGuard, homeSlotManager);
        this.hubManager = new HubManager(this, databaseManager, dbExecutor, teleportManager);
        this.spawnManager = new SpawnManager(this, teleportManager);
        this.migrationManager = new EssentialsMigrationManager(this, dbExecutor);
        this.guiListener = new GuiListener(this, teleportManager);

        this.landmarkManager = new LandmarkManager(this,
                new LandmarkRepository(databaseManager),
                new LandmarkHeatRepository(databaseManager),
                new MetaRepository(databaseManager),
                dbExecutor, economy, claimGuard, teleportManager,
                new LandmarkListGui(this), new LandmarkEditGui(this), new LandmarkHelpGui(this),
                new LandmarkBlacklistRepository(databaseManager), new LandmarkBlacklistGui(this));
        this.landmarkManager.reload();
        this.landmarkGuiListener = new LandmarkGuiListener(this, landmarkManager);

        // The broadcast only holds location snapshots in memory; nothing here outlives a restart,
        // which is exactly what an expiring chat button should do.
        this.ctpManager = new CtpManager(this, economy, teleportManager);

        // The main cities are read into the cache before any command is registered: a player who
        // types /hub in the first second after the server started must not be told that the main
        // city does not exist.
        this.hubManager.loadHubs();

        rtpEngine.start();

        registerCommands();
        getServer().getPluginManager().registerEvents(new PlayerListener(teleportManager, homeSlotManager), this);
        getServer().getPluginManager().registerEvents(guiListener, this);
        getServer().getPluginManager().registerEvents(landmarkGuiListener, this);
        getServer().getPluginManager().registerEvents(new EconomyHookListener(this), this);
        scheduleEconomyRetries();
        scheduleEconomyWatch();

        ConsoleLog.info("lifecycle.enabled", getServer().getName(), getServer().getVersion());
    }

    @Override
    public void onDisable() {
        if (teleportManager != null) {
            teleportManager.shutdown();
        }
        if (landmarkManager != null) {
            landmarkManager.shutdown();
        }
        if (claimGuard != null) {
            claimGuard.shutdown();
        }
        if (rtpScheduler != null) {
            rtpScheduler.cancelAll();
        }
        // Drain the queued writes before the connection goes away. Closing first would turn the
        // last /sethome of the session into a lost transaction with a stack trace nobody reads.
        if (dbExecutor != null && !dbExecutor.awaitTermination(5000)) {
            ConsoleLog.warn("lifecycle.db-not-drained");
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
        // Cancel on both schedulers this plugin uses. Entity-scheduler tasks are cancelled
        // automatically when their entity goes away, so they need no explicit cleanup here.
        getServer().getGlobalRegionScheduler().cancelTasks(this);
        getServer().getAsyncScheduler().cancelTasks(this);
        ConsoleLog.info("lifecycle.disabled");
    }

    /**
     * Copy legacy config values into the new commands.* structure if the new keys are missing.
     */
    private void migrateLegacyConfig() {
        FileConfiguration config = getConfig();
        if (!config.contains("commands")) {
            config.createSection("commands");
        }

        migrateCommandConfig(config, "rtp", "rtp.cooldown", 15);
        migrateCommandConfig(config, "home", "home.cooldown", 0);
        migrateCommandConfig(config, "tpa", "tpa.cooldown", 15);
        migrateCommandConfig(config, "tphere", "tphere.cooldown", 15);

        // Legacy global delay becomes the default for each command if not already set
        if (config.contains("teleport.delay")) {
            int legacyDelay = config.getInt("teleport.delay", 5);
            for (String key : new String[]{"rtp", "home", "tpa", "tphere"}) {
                if (!config.contains("commands." + key + ".delay")) {
                    config.set("commands." + key + ".delay", legacyDelay);
                }
            }
        }

        saveConfig();
    }

    private void migrateCommandConfig(@NotNull FileConfiguration config, @NotNull String commandKey, @NotNull String legacyKey, int defaultValue) {
        if (!config.contains("commands." + commandKey + ".cooldown") && config.contains(legacyKey)) {
            config.set("commands." + commandKey + ".cooldown", config.getInt(legacyKey, defaultValue));
        }
    }

    /**
     * Register the commands of every enabled {@link CommandClass}. A disabled class has its
     * commands unregistered, so they are invisible to players and tab completion.
     */
    private void registerCommands() {
        for (CommandClass commandClass : CommandClass.values()) {
            if (commandClass.isEnabled(this)) {
                registerCommandClass(commandClass);
            } else {
                commandClass.unregisterAll(this);
                ConsoleLog.info("lifecycle.command-class-disabled", commandClass.configKey(),
                        String.join(", ", commandClass.commands()));
            }
        }

        // Administrative commands are always registered; access is controlled by permission.
        EasyTPCommand adminCommand = new EasyTPCommand(this, migrationManager);
        setExecutor("easytp", adminCommand);
        setTabCompleter("easytp", adminCommand);
    }

    private void registerCommandClass(@NotNull CommandClass commandClass) {
        switch (commandClass) {
            case RTP -> {
                setExecutor("rtp", new RtpCommand(teleportManager));
                setTabCompleter("rtp", new RtpTabCompleter(teleportManager));
            }
            case PLAYER_TELEPORT -> {
                setExecutor("tpa", new TpaCommand(teleportManager));
                setExecutor("tphere", new TpHereCommand(teleportManager));
                setExecutor("tpaccept", new TpAcceptCommand(teleportManager));
                setExecutor("tpdeny", new TpDenyCommand(teleportManager));
            }
            case HOME -> {
                setExecutor("home", new HomeCommand(teleportManager));
                setTabCompleter("home", new HomeTabCompleter(teleportManager));
                setExecutor("sethome", new SetHomeCommand(teleportManager));
                setExecutor("delhome", new DelHomeCommand(teleportManager));
                setTabCompleter("delhome", new HomeTabCompleter(teleportManager));
                setExecutor("homelist", new HomeListCommand(teleportManager, guiListener));
            }
            case BACK -> setExecutor("back", new BackCommand(teleportManager));
            case HUB -> {
                setExecutor("hub", new HubCommand(hubManager));
                setTabCompleter("hub", new HubTabCompleter(hubManager));
                setExecutor("sethub", new SetHubCommand(hubManager));
                setExecutor("hubs", new HubsCommand(hubManager));
                setExecutor("delhub", new DelHubCommand(hubManager));
            }
            case SPAWN -> setExecutor("spawn", new SpawnCommand(spawnManager));
            case BUY_HOME -> setExecutor("buyhome", new BuyHomeCommand(homeSlotManager));
            case SWARP -> {
                SwarpCommand command = new SwarpCommand(landmarkManager);
                setExecutor("swarp", command);
                setTabCompleter("swarp", new SwarpTabCompleter(landmarkManager));
            }
            case CTP -> setExecutor("ctp", new CtpCommand(ctpManager));
        }
    }

    private void setExecutor(@NotNull String name, @NotNull CommandExecutor executor) {
        Objects.requireNonNull(getCommand(name), "Command not declared in plugin.yml: " + name).setExecutor(executor);
    }

    private void setTabCompleter(@NotNull String name, @NotNull TabCompleter completer) {
        Objects.requireNonNull(getCommand(name), "Command not declared in plugin.yml: " + name).setTabCompleter(completer);
    }

    /**
     * Outcome of {@link #reloadConfiguration()}.
     *
     * @param applied         whether the new configuration was applied
     * @param restartRequired settings that changed but only take effect after a restart
     */
    public record ReloadResult(boolean applied, @NotNull List<String> restartRequired) {

        static ReloadResult aborted() {
            return new ReloadResult(false, List.of());
        }
    }

    /**
     * Re-read {@code config.yml} and the language files, then push the new values into the
     * managers.
     *
     * <p>The file is parsed before anything is applied. A malformed {@code config.yml} otherwise
     * makes {@code YamlConfiguration} fall back to defaults silently, which would quietly reset
     * every setting instead of reporting the problem.</p>
     *
     * @return the outcome, including settings that still require a restart
     */
    @NotNull
    public ReloadResult reloadConfiguration() {
        if (!isConfigFileParsable()) {
            return ReloadResult.aborted();
        }

        reloadConfig();
        String locale = getConfig().getString("language", "en");
        // Console first, so a problem loading the language files is already reported in the locale
        // the operator just selected.
        ConsoleLog.load(this, locale);
        MessageUtil.load(this, locale);
        // Re-read the debug switches so /easytp reload can turn diagnostics on or off live.
        DebugLog.init(this);
        rtpEngine.reload();
        teleportManager.onConfigReload();
        homeSlotManager.reload();
        landmarkManager.reload();
        // 允许 /easytp reload 直接切换 economy.provider，而不必重启服务器。
        refreshEconomy("reload", true);
        // Re-reads the claim switches and rebuilds the cell index, so a padding change applies to
        // the next /rtp rather than to the next restart.
        claimGuard.reload();

        List<String> restartRequired = detectRestartOnlyChanges();
        if (restartRequired.isEmpty()) {
            ConsoleLog.info("lifecycle.reload-ok");
        } else {
            ConsoleLog.info("lifecycle.reload-restart-required", String.join(", ", restartRequired));
        }
        DebugLog.metric("reload", "debug.enabled=%s summaryInterval=%ds restartRequired=%s",
                DebugLog.isEnabled(), DebugLog.summaryIntervalSeconds(), restartRequired);
        return new ReloadResult(true, restartRequired);
    }

    /**
     * Record the settings that are only read during {@code onEnable}, so a later reload can
     * report changes to them instead of silently ignoring those changes.
     */
    private void snapshotStartupOnlySettings() {
        startupCommandClassState.clear();
        for (CommandClass commandClass : CommandClass.values()) {
            startupCommandClassState.put(commandClass.configKey(), commandClass.isEnabled(this));
        }
        startupDatabaseFile = getConfig().getString("database.file", "data.db");
    }

    /**
     * Compare the current configuration against the startup snapshot and list what cannot be
     * hot-reloaded. Command classes are (un)registered once in {@code onEnable}, and the SQLite
     * connection is already open, so neither can change while the server runs.
     */
    @NotNull
    private List<String> detectRestartOnlyChanges() {
        List<String> changed = new ArrayList<>();
        for (CommandClass commandClass : CommandClass.values()) {
            Boolean wasEnabled = startupCommandClassState.get(commandClass.configKey());
            if (wasEnabled != null && wasEnabled != commandClass.isEnabled(this)) {
                changed.add("commands." + commandClass.configKey() + ".enable");
            }
        }
        String databaseFile = getConfig().getString("database.file", "data.db");
        if (startupDatabaseFile != null && !startupDatabaseFile.equals(databaseFile)) {
            changed.add("database.file");
        }
        return changed;
    }

    /**
     * Validate {@code config.yml} by parsing it directly, so a syntax error aborts the reload
     * instead of silently reverting every setting to its default.
     */
    private boolean isConfigFileParsable() {
        File file = new File(getDataFolder(), "config.yml");
        if (!file.isFile()) {
            return true;
        }
        try {
            YamlConfiguration probe = new YamlConfiguration();
            probe.loadFromString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            return true;
        } catch (IOException | InvalidConfigurationException e) {
            ConsoleLog.severe("lifecycle.reload-aborted", e.getMessage());
            return false;
        }
    }

    public static EasyTPPlugin getInstance() {
        return instance;
    }

    public TeleportManager getTeleportManager() {
        return teleportManager;
    }

    public HubManager getHubManager() {
        return hubManager;
    }

    public SpawnManager getSpawnManager() {
        return spawnManager;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public GuiListener getGuiListener() {
        return guiListener;
    }

    /**
     * The economy bridge the paid features charge against.
     *
     * <p>This is the stable wrapper, not the currently selected backend; {@link #getEconomyDelegate()}
     * exposes the backend that is active right now for diagnostics.</p>
     *
     * @return the bridge, never {@code null}; inactive when no economy is available
     */
    @NotNull
    public EconomyBridge getEconomy() {
        return economy;
    }

    /**
     * 当前实际生效的经济后端（诊断用途）。
     *
     * @return the active backend, never {@code null}
     */
    @NotNull
    public EconomyBridge getEconomyDelegate() {
        return economy.delegate();
    }

    /**
     * 经济后端被解析的次数，含启动时的一次。
     *
     * @return 解析次数
     */
    public int getEconomyResolutionCount() {
        return economyResolutionCount;
    }

    /**
     * 最近一次解析经济后端的原因（startup / retry / reload / service-register 等）。
     *
     * @return 触发来源
     */
    @NotNull
    public String getEconomyResolutionTrigger() {
        return economyResolutionTrigger;
    }

    /**
     * 重新按配置解析经济后端，只有在结果变化（或强制替换）时才回报到控制台。
     *
     * @param trigger 触发原因，用于诊断
     * @param force   true 时即使后端描述相同也换成新实例（服务重新注册时旧 provider 可能已失效）
     * @return 是否发生了替换
     */
    public synchronized boolean refreshEconomy(@NotNull String trigger, boolean force) {
        if (!isEnabled() || economy == null) {
            return false;
        }
        EconomyBridge next = EconomyBridgeFactory.resolve(this);
        economyResolutionCount++;
        economyResolutionTrigger = trigger;
        boolean swapped = economy.swap(next, force);
        if (swapped) {
            String mode = EconomyBridgeFactory.normalizeMode(
                    getConfig().getString("economy.provider", EconomyBridgeFactory.MODE_AUTO));
            EconomyBridgeFactory.report(mode, economy.delegate());
        }
        return swapped;
    }

    /**
     * 延迟若干 tick 后重新评估经济后端。
     *
     * @param delayTicks 延迟（tick），至少 1
     * @param trigger    触发原因
     */
    public void scheduleEconomyRecheck(long delayTicks, @NotNull String trigger) {
        if (!isEnabled()) {
            return;
        }
        getServer().getGlobalRegionScheduler().runDelayed(this,
                task -> refreshEconomy(trigger, false), Math.max(1L, delayTicks));
    }

    /**
     * 定期重新评估经济后端：EasyEconomy 执行 /easyeconomy reload 切换 INTERNAL/Vault 时不会触发
     * ServiceRegisterEvent，只能由低频轮询发现变化；后端未变化时 swap 不会替换实例。
     */
    private void scheduleEconomyWatch() {
        long periodTicks = Math.max(200L, getConfig().getLong("economy.watch-interval-ticks", 600L));
        getServer().getGlobalRegionScheduler().runAtFixedRate(this,
                task -> refreshEconomy("watch", false), periodTicks, periodTicks);
    }

    /**
     * 启动后的几轮延迟重试，兜底那些既不触发 ServiceRegisterEvent（例如服务早已注册但读取失败）
     * 或事件发生在本插件注册监听之前的加载顺序问题。
     */
    private void scheduleEconomyRetries() {
        long[] delays = {10L, 40L, 120L, 300L};
        for (long delay : delays) {
            getServer().getGlobalRegionScheduler().runDelayed(this,
                    task -> refreshEconomy("retry", false), delay);
        }
    }

    @NotNull
    public HomeSlotManager getHomeSlotManager() {
        return homeSlotManager;
    }

    @NotNull
    public LandmarkManager getLandmarkManager() {
        return landmarkManager;
    }
}
