package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.io.File;
import java.util.*;

/** Достижения клана (achievements.yml) и клановые титулы. Только главный поток. */
public final class ClanAchievementManager {
    public record Def(String id, String name, String description, Material icon, String stat, long target,
                      long exp, int points, long balance, String title) {}

    private final DiamondClans plugin;
    private final Map<String, Def> defs = new LinkedHashMap<>();

    public ClanAchievementManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "achievements.yml");
        if (!f.exists()) plugin.saveResource("achievements.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        defs.clear();
        ConfigurationSection s = y.getConfigurationSection("achievements");
        if (s == null) return;
        for (String id : s.getKeys(false)) {
            ConfigurationSection a = s.getConfigurationSection(id);
            if (a == null) continue;
            Material m = Material.matchMaterial(a.getString("icon", "PAPER"));
            defs.put(id, new Def(id, a.getString("name", id), a.getString("description", ""), m != null ? m : Material.PAPER,
                    a.getString("stat", ""), a.getLong("target", 1), a.getLong("rewards.exp", 0), a.getInt("rewards.points", 0),
                    a.getLong("rewards.balance", 0), a.getString("rewards.title", "")));
        }
    }

    public Collection<Def> all() { return defs.values(); }

    public long stat(Clan c, String key) {
        return switch (key) {
            case "kills" -> c.kills;
            case "wins" -> c.wins;
            case "level" -> c.level;
            case "war_points" -> c.warPoints;
            case "treasury" -> c.balance;
            default -> c.stats.getOrDefault(key, 0L);
        };
    }

    public void inc(Clan c, String key, long amount) {
        if (amount <= 0) return;
        c.stats.merge(key, amount, Long::sum);
        plugin.extra().saveStat(c.id, key, c.stats.get(key));
        check(c);
    }

    public void check(Clan c) {
        for (Def d : defs.values()) {
            if (c.achievements.containsKey(d.id())) continue;
            if (stat(c, d.stat()) >= d.target()) grant(c, d);
        }
    }

    public void checkAll() {
        for (Clan c : plugin.clans().allClans()) check(c);
    }

    private void grant(Clan c, Def d) {
        long now = System.currentTimeMillis();
        if (c.achievements.putIfAbsent(d.id(), now) != null) return; // защита от повторной выдачи
        plugin.extra().saveAchievement(c.id, d.id(), now);
        plugin.clans().repo().addHistory(c.id, "ACHIEVEMENT", "Достижение: " + d.name());
        c.points += d.points();
        if (d.balance() > 0) {
            long cap = plugin.bank().capacity(c);
            c.balance = Math.min(cap, c.balance + d.balance());
        }
        if (!d.title().isEmpty()) {
            Set<String> titles = titles(c);
            titles.add(d.title());
            c.meta.put("titles", String.join("|", titles));
            plugin.extra().saveMeta(c.id, "titles", c.meta.get("titles"));
        }
        plugin.clans().repo().saveClan(c);
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, "achievement-unlocked", "name", d.name(), "description", d.description());
        }
        if (d.exp() > 0) plugin.levels().addExp(c, d.exp(), "ACHIEVEMENT");
    }

    public Set<String> titles(Clan c) {
        Set<String> out = new LinkedHashSet<>();
        String s = c.meta.get("titles");
        if (s != null && !s.isEmpty()) out.addAll(Arrays.asList(s.split("\\|")));
        return out;
    }

    public boolean setTitle(Clan c, String title) {
        if (!titles(c).contains(title)) return false;
        c.meta.put("title", title);
        plugin.extra().saveMeta(c.id, "title", title);
        return true;
    }
}
