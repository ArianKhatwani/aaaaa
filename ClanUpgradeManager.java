package ru.diamondsmp.clans.manager;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.util.*;

/** Древо развития (upgrades.yml). Только главный поток. */
public final class ClanUpgradeManager {
    public record Category(String id, String name, Material icon, int minClanLevel) {}

    public record Def(String id, String category, String name, Material icon, String description, String effect,
                      int[] costs, double[] values, int[] requiredClanLevel, String reqUpgrade, int reqUpgradeLevel) {
        public int maxLevel() { return costs.length; }
    }

    private final DiamondClans plugin;
    private final Map<String, Category> categories = new LinkedHashMap<>();
    private final Map<String, Def> defs = new LinkedHashMap<>();

    public ClanUpgradeManager(DiamondClans plugin) { this.plugin = plugin; }

    private static Material mat(String s, Material fallback) {
        Material m = s == null ? null : Material.matchMaterial(s);
        return m != null ? m : fallback;
    }

    public void load() {
        File f = new File(plugin.getDataFolder(), "upgrades.yml");
        if (!f.exists()) plugin.saveResource("upgrades.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        categories.clear();
        defs.clear();
        ConfigurationSection cs = y.getConfigurationSection("categories");
        if (cs != null) for (String id : cs.getKeys(false)) {
            ConfigurationSection c = cs.getConfigurationSection(id);
            if (c == null) continue;
            categories.put(id, new Category(id, c.getString("name", id), mat(c.getString("icon"), Material.PAPER), c.getInt("min-clan-level", 1)));
        }
        ConfigurationSection us = y.getConfigurationSection("upgrades");
        if (us != null) for (String id : us.getKeys(false)) {
            ConfigurationSection u = us.getConfigurationSection(id);
            if (u == null) continue;
            List<Integer> costs = u.getIntegerList("costs");
            List<Double> values = u.getDoubleList("values");
            if (costs.isEmpty() || costs.size() != values.size() || !categories.containsKey(u.getString("category", ""))) {
                plugin.getLogger().warning("upgrades.yml: некорректное улучшение '" + id + "' пропущено");
                continue;
            }
            List<Integer> rl = u.getIntegerList("required-clan-level");
            int[] reqLevels = new int[costs.size()];
            for (int i = 0; i < reqLevels.length; i++) reqLevels[i] = i < rl.size() ? rl.get(i) : 0;
            double[] vals = values.stream().mapToDouble(Double::doubleValue).toArray();
            defs.put(id, new Def(id, u.getString("category"), u.getString("name", id), mat(u.getString("icon"), Material.PAPER),
                    u.getString("description", ""), u.getString("effect", ""),
                    costs.stream().mapToInt(Integer::intValue).toArray(), vals, reqLevels,
                    u.getString("requires-upgrade.id"), u.getInt("requires-upgrade.level", 1)));
        }
    }

    public Collection<Category> categories() { return categories.values(); }
    public Category category(String id) { return categories.get(id); }
    public Def def(String id) { return defs.get(id); }

    public List<Def> defsOf(String category) {
        List<Def> out = new ArrayList<>();
        for (Def d : defs.values()) if (d.category().equals(category)) out.add(d);
        return out;
    }

    public int level(Clan c, String id) { return c.upgrades.getOrDefault(id, 0); }

    /** Суммарное значение эффекта данного типа для клана. */
    public double effect(Clan c, String effect) {
        double sum = 0;
        for (Def d : defs.values()) {
            if (!d.effect().equals(effect)) continue;
            int lvl = Math.min(level(c, d.id()), d.maxLevel());
            if (lvl > 0) sum += d.values()[lvl - 1];
        }
        return sum;
    }

    public boolean categoryUnlocked(Clan c, Category cat) { return c.level >= cat.minClanLevel(); }

    public Result buy(Player p, String id) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "buy_upgrades")) return Result.fail("no-permission");
        Clan c = plugin.clans().getClan(me.clanId);
        Def d = defs.get(id);
        if (c == null || d == null) return Result.fail("unknown-command");
        Category cat = categories.get(d.category());
        if (!categoryUnlocked(c, cat)) return Result.fail("upgrade-category-locked", "level", String.valueOf(cat.minClanLevel()));
        int cur = level(c, id);
        if (cur >= d.maxLevel()) return Result.fail("upgrade-max");
        if (c.level < d.requiredClanLevel()[cur]) return Result.fail("upgrade-req-level", "level", String.valueOf(d.requiredClanLevel()[cur]));
        if (d.reqUpgrade() != null && level(c, d.reqUpgrade()) < d.reqUpgradeLevel()) {
            Def r = defs.get(d.reqUpgrade());
            return Result.fail("upgrade-req-upgrade", "name", r != null ? r.name() : d.reqUpgrade(), "level", String.valueOf(d.reqUpgradeLevel()));
        }
        int cost = d.costs()[cur];
        if (c.points < cost) return Result.fail("upgrade-no-points", "cost", String.valueOf(cost), "points", String.valueOf(c.points));
        c.points -= cost;
        c.upgrades.put(id, cur + 1);
        plugin.clans().repo().saveClan(c);
        plugin.clans().repo().saveUpgrade(c.id, id, cur + 1);
        plugin.clans().repo().addHistory(c.id, "UPGRADE", p.getName() + " улучшил «" + d.name().replaceAll("&.", "") + "» до уровня " + (cur + 1));
        plugin.messages().send(p, "upgrade-bought", "name", d.name(), "level", String.valueOf(cur + 1), "points", String.valueOf(c.points));
        return Result.ok();
    }
}
