package ru.diamondsmp.clans.manager;

import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.io.File;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Уровни, опыт и очки развития клана (levels.yml). Вызывать только из главного потока. */
public final class ClanLevelManager {
    private final DiamondClans plugin;
    private int maxLevel = 50;
    private double base = 400;
    private double exponent = 1.5;
    private int defaultPoints = 1;
    private final Map<Integer, Long> overrides = new HashMap<>();
    private final Map<Integer, Integer> memberBonus = new HashMap<>();
    private YamlConfiguration cfg = new YamlConfiguration();

    public ClanLevelManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "levels.yml");
        if (!f.exists()) plugin.saveResource("levels.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        maxLevel = Math.max(1, cfg.getInt("max-level", 50));
        base = cfg.getDouble("formula.base", 400);
        exponent = cfg.getDouble("formula.exponent", 1.5);
        defaultPoints = Math.max(0, cfg.getInt("default-points", 1));
        overrides.clear();
        memberBonus.clear();
        ConfigurationSection ov = cfg.getConfigurationSection("overrides");
        if (ov != null) for (String k : ov.getKeys(false)) {
            try { overrides.put(Integer.parseInt(k), ov.getLong(k)); } catch (NumberFormatException ignored) { }
        }
        ConfigurationSection mb = cfg.getConfigurationSection("member-limit-bonus");
        if (mb != null) for (String k : mb.getKeys(false)) {
            try { memberBonus.put(Integer.parseInt(k), mb.getInt(k)); } catch (NumberFormatException ignored) { }
        }
    }

    public int maxLevel() { return maxLevel; }

    /** Опыт, необходимый для перехода с уровня level на level+1. */
    public long requiredExp(int level) {
        Long o = overrides.get(level);
        if (o != null) return Math.max(1, o);
        return Math.max(1, Math.round(base * Math.pow(Math.max(1, level), exponent)));
    }

    public int memberLimit(Clan c) {
        int limit = plugin.getConfig().getInt("clan.base-max-members", 10);
        for (Map.Entry<Integer, Integer> e : memberBonus.entrySet()) {
            if (c.level >= e.getKey()) limit += e.getValue();
        }
        limit += (int) plugin.upgrades().effect(c, "member-slots");
        return limit;
    }

    public String progressBar(Clan c, int length) {
        double ratio = c.level >= maxLevel ? 1.0 : Math.min(1.0, (double) c.exp / requiredExp(c.level));
        int filled = (int) Math.round(ratio * length);
        StringBuilder sb = new StringBuilder("&a");
        for (int i = 0; i < length; i++) {
            if (i == filled) sb.append("&7");
            sb.append("█");
        }
        return sb.toString();
    }

    public void addExp(Clan clan, long amount, String reason) {
        if (amount <= 0 || clan.level >= maxLevel) return;
        try {
            clan.totalExp = Math.addExact(clan.totalExp, amount);
        } catch (ArithmeticException e) {
            return;
        }
        clan.exp += amount;
        while (clan.level < maxLevel && clan.exp >= requiredExp(clan.level)) {
            clan.exp -= requiredExp(clan.level);
            clan.level++;
            onLevelUp(clan);
        }
        if (clan.level >= maxLevel) clan.exp = 0;
        plugin.achievements().check(clan);
        plugin.clans().repo().saveClan(clan);
    }

    /** Установка уровня администратором (без начисления наград). */
    public void setLevel(Clan clan, int level) {
        clan.level = Math.max(1, Math.min(maxLevel, level));
        clan.exp = 0;
        plugin.clans().repo().saveClan(clan);
        plugin.clans().repo().addHistory(clan.id, "LEVEL", "Уровень установлен администратором: " + clan.level);
    }

    private void onLevelUp(Clan clan) {
        int lvl = clan.level;
        ConfigurationSection r = cfg.getConfigurationSection("rewards." + lvl);
        int points = r != null ? Math.max(0, r.getInt("points", defaultPoints)) : defaultPoints;
        long money = r != null ? Math.max(0, r.getLong("balance", 0)) : 0;
        String note = r != null ? r.getString("note", "") : "";
        clan.points += points;
        try { clan.balance = Math.addExact(clan.balance, money); } catch (ArithmeticException ignored) { }
        plugin.clans().repo().addHistory(clan.id, "LEVEL", "Достигнут уровень " + lvl + " (+" + points + " очк. развития)");

        Messages m = plugin.messages();
        Sound sound = null;
        try {
            NamespacedKey key = NamespacedKey.fromString(plugin.getConfig().getString("levelup.sound", "ui.toast.challenge_complete"));
            if (key != null) sound = Registry.SOUNDS.get(key);
        } catch (Exception ignored) { }
        Particle particle = plugin.cosmetics().particle(clan);
        int count = plugin.getConfig().getInt("levelup.particle-count", 60);

        for (ClanMember mem : plugin.clans().membersOf(clan)) {
            Player p = Bukkit.getPlayer(mem.uuid);
            if (p == null) continue;
            p.showTitle(Title.title(
                    m.component("levelup-title", "level", String.valueOf(lvl)),
                    m.component("levelup-subtitle", "name", clan.name, "points", String.valueOf(points)),
                    Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofMillis(600))));
            if (sound != null) p.playSound(p.getLocation(), sound, 1f, 1f);
            if (particle != null) p.getWorld().spawnParticle(particle, p.getLocation().add(0, 1, 0), count, 0.6, 0.8, 0.6, 0.15);
            if (!note.isEmpty()) m.send(p, "levelup-note", "level", String.valueOf(lvl), "note", note);
        }
        if (plugin.getConfig().getBoolean("levelup.broadcast", true)
                && lvl >= plugin.getConfig().getInt("levelup.broadcast-min-level", 2)) {
            Bukkit.broadcast(m.component("levelup-broadcast", "name", clan.name,
                    "tag", clan.color + clan.tag, "level", String.valueOf(lvl)));
        }
    }
}
