package ru.diamondsmp.clans;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import ru.diamondsmp.clans.command.ClanAdminCommand;
import ru.diamondsmp.clans.command.ClanCommand;
import ru.diamondsmp.clans.db.ClanRepository;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.db.Database;
import ru.diamondsmp.clans.economy.Economy;
import ru.diamondsmp.clans.economy.InternalEconomy;
import ru.diamondsmp.clans.economy.VaultEconomy;
import ru.diamondsmp.clans.gui.GuiManager;
import ru.diamondsmp.clans.listener.DiplomacyListener;
import ru.diamondsmp.clans.listener.PlayerListener;
import ru.diamondsmp.clans.listener.QuestListener;
import ru.diamondsmp.clans.manager.*;
import ru.diamondsmp.clans.placeholder.ClanPlaceholderManager;

import java.io.File;

public final class DiamondClans extends JavaPlugin {
    private Database database;
    private ClanRepository repository;
    private Messages messages;
    private ClanRoleManager roles;
    private ClanLevelManager levels;
    private ClanManager clans;
    private ClanTabManager tab;
    private ClanPlaceholderManager placeholders;
    private Economy economy;
    private GuiManager gui;
    private ClanStatsManager stats;
    private ClanUpgradeManager upgrades;
    private ClanBankManager bank;
    private ExtraRepository extra;
    private ClanAchievementManager achievements;
    private ClanQuestManager quests;
    private ClanDiplomacyManager diplomacy;
    private ClanRankingManager rankings;
    private ClanTerritoryManager territories;
    private ClanWarManager wars;
    private ClanCosmeticsManager cosmetics;
    private ClanMarketManager market;
    private ClanEventManager events;
    private ClanEnterpriseManager enterprises;
    private NewYearManager newYear;
    private HatManager hats;
    private AdventManager advent;
    private DiamondTokenManager tokens;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        messages = new Messages(this);
        messages.load();
        roles = new ClanRoleManager(this);
        roles.load();
        levels = new ClanLevelManager(this);
        levels.load();
        upgrades = new ClanUpgradeManager(this);
        upgrades.load();
        bank = new ClanBankManager(this);
        achievements = new ClanAchievementManager(this);
        achievements.load();
        quests = new ClanQuestManager(this);
        quests.load();
        diplomacy = new ClanDiplomacyManager(this);
        rankings = new ClanRankingManager(this);
        territories = new ClanTerritoryManager(this);
        wars = new ClanWarManager(this);
        wars.load();
        cosmetics = new ClanCosmeticsManager(this);
        cosmetics.load();
        market = new ClanMarketManager(this);
        events = new ClanEventManager(this);
        events.load();
        enterprises = new ClanEnterpriseManager(this);
        enterprises.load();
        newYear = new NewYearManager(this);
        newYear.load();
        hats = new HatManager(this);
        hats.load();
        advent = new AdventManager(this);
        advent.load();
        tokens = new DiamondTokenManager(this);
        tokens.load();

        try {
            getDataFolder().mkdirs();
            database = new Database(new File(getDataFolder(), "clans.db"), getLogger());
            repository = new ClanRepository(database);
            ClanRepository.Snapshot snap = repository.loadAll();
            if (getConfig().getString("economy.provider", "internal").equalsIgnoreCase("vault")) {
                economy = new VaultEconomy(getLogger());
                getLogger().info("Экономика: Vault (провайдер ищется при первом использовании).");
            } else {
                economy = new InternalEconomy(repository, snap.balances(), getConfig().getLong("economy.starting-balance", 0));
            }
            clans = new ClanManager(this, repository, snap);
            bank.loadState();
            extra = new ExtraRepository(database);
            ExtraRepository.Extra ex = extra.loadAll();
            for (var c : clans.allClans()) {
                c.stats.putAll(ex.stats().getOrDefault(c.id, java.util.Map.of()));
                c.meta.putAll(ex.meta().getOrDefault(c.id, java.util.Map.of()));
                c.achievements.putAll(ex.achievements().getOrDefault(c.id, java.util.Map.of()));
            }
            quests.init(ex);
            diplomacy.init(ex);
            territories.load();
            territories.init(ex);
            wars.init(ex, extra.loadLastWarEnds());
            market.init();
            market.initOrders();
            enterprises.init(extra.loadEnterprises());
            roles.init(extra.loadCustomRoles(), extra.loadRolePerms());
        } catch (Exception e) {
            getLogger().severe("Не удалось инициализировать базу данных: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // Косметика грузится отдельно: если с ней что-то не так, кланы всё равно работают
        try {
            newYear.init(extra.loadNyStructures(), extra.loadNyPlayers());
            hats.init(extra.loadHats(), extra.loadEquipped());
            advent.init(extra.loadAdventClaims());
        } catch (Exception e) {
            getLogger().warning("Не удалось загрузить данные новогодней косметики: " + e);
        }

        placeholders = new ClanPlaceholderManager(this);
        tab = new ClanTabManager(this);
        gui = new GuiManager(this);
        stats = new ClanStatsManager(this);

        var pm = getServer().getPluginManager();
        pm.registerEvents(new PlayerListener(this), this);
        pm.registerEvents(new ClanChatManager(this), this);
        pm.registerEvents(gui, this);
        pm.registerEvents(stats, this);
        pm.registerEvents(new QuestListener(this), this);
        pm.registerEvents(new DiplomacyListener(this), this);
        pm.registerEvents(wars, this);
        pm.registerEvents(events, this);
        pm.registerEvents(newYear, this);
        pm.registerEvents(hats, this);
        pm.registerEvents(tokens, this);

        ClanCommand cc = new ClanCommand(this);
        getCommand("clan").setExecutor(cc);
        getCommand("clan").setTabCompleter(cc);
        ClanAdminCommand ac = new ClanAdminCommand(this);
        getCommand("clanadmin").setExecutor(ac);
        getCommand("clanadmin").setTabCompleter(ac);

        tab.cleanupLeftovers();
        tab.refreshAll();
        Bukkit.getScheduler().runTaskTimer(this, guard("stats.cleanup", stats::cleanup), 20L * 600, 20L * 600);
        Bukkit.getScheduler().runTaskTimer(this, guard("territories.tick", territories::tick), 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, guard("wars.tick", wars::tick), 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, guard("events.tick", events::tick), 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, guard("enterprises.tick", enterprises::tick), 20L * 90, 20L * 60);
        Bukkit.getScheduler().runTaskTimer(this, guard("newYear.effectsTick", newYear::effectsTick), 20L, 2L);
        Bukkit.getScheduler().runTaskTimer(this, guard("newYear.twinkleTick", newYear::twinkleTick), 40L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, guard("hats.tick", hats::tick), 20L, 2L);
        Bukkit.getScheduler().runTask(this, newYear::spawnAllLoaded);
        Bukkit.getScheduler().runTaskTimer(this, guard("quests.tick", quests::tick), 20L * 5, 20L * 300);
        Bukkit.getScheduler().runTaskTimer(this, guard("quests.flush", quests::flush), 20L * 30, 20L * 30);
        Bukkit.getScheduler().runTaskTimer(this, guard("achievements.checkAll", achievements::checkAll), 20L * 60, 20L * 60);
        Bukkit.getScheduler().runTaskTimer(this, guard("bank.collectDues", bank::collectDues), 20L * 120, 20L * 300);
        rankings.startTimer();

        if (pm.getPlugin("PlaceholderAPI") != null) {
            try {
                new ru.diamondsmp.clans.placeholder.PapiExpansion(this).register();
                getLogger().info("Интеграция с PlaceholderAPI включена.");
            } catch (Throwable t) {
                getLogger().warning("Не удалось подключить PlaceholderAPI: " + t);
            }
        }
        getLogger().info("DiamondClans " + getPluginMeta().getVersion() + " включён. Кланов: " + clans.allClans().size());
    }

    @Override
    public void onDisable() {
        if (events != null) events.stop();
        if (newYear != null) newYear.shutdown();
        if (hats != null) hats.shutdown();
        if (tokens != null) tokens.shutdown();
        if (tab != null) tab.shutdown();
        if (quests != null) quests.flush();
        if (clans != null) clans.shutdown();
        if (database != null) database.close();
    }

    public void reloadAll() {
        reloadConfig();
        messages.load();
        roles.load();
        levels.load();
        upgrades.load();
        achievements.load();
        quests.load();
        territories.load();
        wars.load();
        cosmetics.load();
        events.load();
        enterprises.load();
        newYear.load();
        hats.load();
        advent.load();
        tokens.load();
        if (economy instanceof InternalEconomy ie) ie.setStartingBalance(getConfig().getLong("economy.starting-balance", 0));
        tab.refreshAll();
    }

    private final java.util.Map<String, Long> lastTaskError = new java.util.HashMap<>();

    /** Защита периодических задач: ошибка в одной не ломает плагин и не забивает консоль (лог раз в минуту). */
    private Runnable guard(String name, Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (Throwable t) {
                long now = System.currentTimeMillis();
                if (now - lastTaskError.getOrDefault(name, 0L) > 60_000L) {
                    lastTaskError.put(name, now);
                    getLogger().log(java.util.logging.Level.SEVERE, "Ошибка в задаче " + name, t);
                }
            }
        };
    }

    public Messages messages() { return messages; }
    public ClanRoleManager roles() { return roles; }
    public ClanLevelManager levels() { return levels; }
    public ClanManager clans() { return clans; }
    public ClanTabManager tab() { return tab; }
    public ClanPlaceholderManager placeholders() { return placeholders; }
    public Economy economy() { return economy; }
    public GuiManager gui() { return gui; }
    public ClanUpgradeManager upgrades() { return upgrades; }
    public ClanBankManager bank() { return bank; }
    public ExtraRepository extra() { return extra; }
    public ClanAchievementManager achievements() { return achievements; }
    public ClanQuestManager quests() { return quests; }
    public ClanDiplomacyManager diplomacy() { return diplomacy; }
    public ClanRankingManager rankings() { return rankings; }
    public ClanTerritoryManager territories() { return territories; }
    public ClanWarManager wars() { return wars; }
    public ClanCosmeticsManager cosmetics() { return cosmetics; }
    public ClanMarketManager market() { return market; }
    public ClanEventManager events() { return events; }
    public ClanEnterpriseManager enterprises() { return enterprises; }
    public NewYearManager newYear() { return newYear; }
    public HatManager hats() { return hats; }
    public AdventManager advent() { return advent; }
    public DiamondTokenManager tokens() { return tokens; }
}
