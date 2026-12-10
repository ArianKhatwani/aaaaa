package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.util.*;

/** Клановые предприятия (enterprises.yml): покупаются за деньги казны и приносят доход в казну. Только главный поток. */
public final class ClanEnterpriseManager {
    public record Def(String id, String name, Material icon, int minClanLevel, String requiresTerritory, long[] costs, long[] incomes) {
        public int maxLevel() { return costs.length; }
    }

    private final DiamondClans plugin;
    private final Map<String, Def> defs = new LinkedHashMap<>();
    private long periodMs = 3_600_000L;
    private int maxOffline = 24;

    public ClanEnterpriseManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "enterprises.yml");
        if (!f.exists()) plugin.saveResource("enterprises.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        defs.clear();
        periodMs = Math.max(1, y.getLong("settings.payout-minutes", 60)) * 60_000L;
        maxOffline = Math.max(1, y.getInt("settings.max-offline-periods", 24));
        ConfigurationSection ts = y.getConfigurationSection("types");
        if (ts == null) return;
        for (String id : ts.getKeys(false)) {
            ConfigurationSection t = ts.getConfigurationSection(id);
            if (t == null) continue;
            List<Map<?, ?>> levels = t.getMapList("levels");
            if (levels.isEmpty()) { plugin.getLogger().warning("enterprises.yml: у " + id + " нет уровней"); continue; }
            long[] costs = new long[levels.size()], incomes = new long[levels.size()];
            for (int i = 0; i < levels.size(); i++) {
                Object co = levels.get(i).get("cost"), in = levels.get(i).get("income");
                costs[i] = Math.max(0, co instanceof Number n1 ? n1.longValue() : 0L);
                incomes[i] = Math.max(0, in instanceof Number n2 ? n2.longValue() : 0L);
            }
            Material icon = Material.matchMaterial(t.getString("icon", "CHEST"));
            String req = t.getString("requires-territory", "");
            defs.put(id, new Def(id, t.getString("name", id), icon != null ? icon : Material.CHEST, t.getInt("min-clan-level", 1),
                    req.isEmpty() ? "" : req.toUpperCase(), costs, incomes));
        }
    }

    public void init(List<ExtraRepository.EnterpriseRow> rows) {
        for (ExtraRepository.EnterpriseRow r : rows) {
            Clan c = plugin.clans().getClan(r.clanId());
            if (c == null || !defs.containsKey(r.entId())) continue;
            c.enterprises.put(r.entId(), r.level());
            c.enterpriseNext.put(r.entId(), r.nextPayout());
        }
    }

    public Collection<Def> defs() { return defs.values(); }
    public Def def(String id) { return defs.get(id); }
    public long periodMinutes() { return periodMs / 60_000L; }
    public int level(Clan c, String id) { return c.enterprises.getOrDefault(id, 0); }

    public boolean territoryOk(Clan c, Def d) {
        if (d.requiresTerritory().isEmpty()) return true;
        for (var t : plugin.territories().defs()) {
            if (t.type().equals(d.requiresTerritory()) && plugin.territories().ownerId(t.id()) == c.id) return true;
        }
        return false;
    }

    /** Доход за период с учётом улучшения «enterprise-income-percent». */
    public long incomePerPeriod(Clan c, Def d, int level) {
        if (level <= 0) return 0;
        double mult = 1.0 + plugin.upgrades().effect(c, "enterprise-income-percent") / 100.0;
        return Math.round(d.incomes()[Math.min(level, d.maxLevel()) - 1] * mult);
    }

    public Result upgrade(Player p, String id) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_treasury")) return Result.fail("no-permission");
        Clan c = plugin.clans().getClan(me.clanId);
        Def d = defs.get(id);
        if (c == null || d == null) return Result.fail("enterprise-unknown");
        int cur = level(c, id);
        if (cur >= d.maxLevel()) return Result.fail("enterprise-max");
        if (c.level < d.minClanLevel()) return Result.fail("enterprise-level", "level", String.valueOf(d.minClanLevel()));
        if (!territoryOk(c, d)) return Result.fail("enterprise-territory", "type", plugin.territories().typeName(d.requiresTerritory()));
        long cost = d.costs()[cur];
        if (c.balance < cost) return Result.fail("enterprise-funds", "cost", String.valueOf(cost), "balance", String.valueOf(c.balance));
        c.balance -= cost;
        c.enterprises.put(id, cur + 1);
        long next = cur == 0 ? System.currentTimeMillis() + periodMs : c.enterpriseNext.getOrDefault(id, System.currentTimeMillis() + periodMs);
        c.enterpriseNext.put(id, next);
        plugin.clans().repo().saveClan(c);
        plugin.extra().saveEnterprise(c.id, id, cur + 1, next);
        plugin.clans().repo().addTransaction(c.id, p.getUniqueId(), p.getName(), "ENTERPRISE", cost, c.balance);
        plugin.clans().repo().addHistory(c.id, "ENTERPRISE", d.name().replaceAll("&.", "") + " — уровень " + (cur + 1));
        plugin.messages().send(p, "enterprise-built", "name", d.name(), "level", String.valueOf(cur + 1), "cost", String.valueOf(cost),
                "income", String.valueOf(incomePerPeriod(c, d, cur + 1)));
        return Result.ok();
    }

    /** Выплаты (вызывается раз в минуту). */
    public void tick() {
        long now = System.currentTimeMillis();
        for (Clan c : plugin.clans().allClans()) {
            if (c.enterprises.isEmpty()) continue;
            long total = 0;
            for (Map.Entry<String, Integer> en : c.enterprises.entrySet()) {
                Def d = defs.get(en.getKey());
                if (d == null) continue;
                long next = c.enterpriseNext.getOrDefault(en.getKey(), now + periodMs);
                if (now < next) continue;
                long periods = Math.min(maxOffline, (now - next) / periodMs + 1);
                long newNext = next + ((now - next) / periodMs + 1) * periodMs;
                c.enterpriseNext.put(en.getKey(), newNext);
                plugin.extra().saveEnterprise(c.id, en.getKey(), en.getValue(), newNext);
                if (!territoryOk(c, d)) continue; // простой: нужной территории нет
                total += incomePerPeriod(c, d, en.getValue()) * periods;
            }
            if (total <= 0) continue;
            long room = Math.max(0, plugin.bank().capacity(c) - c.balance);
            long paid = Math.min(total, room);
            if (paid <= 0) continue;
            c.balance += paid;
            plugin.clans().repo().saveClan(c);
            plugin.achievements().inc(c, "enterprise_income", paid);
            for (ClanMember m : plugin.clans().membersOf(c)) {
                Player pl = Bukkit.getPlayer(m.uuid);
                if (pl != null && plugin.roles().has(m, "manage_treasury")) plugin.messages().send(pl, "enterprise-payout", "total", String.valueOf(paid));
            }
        }
    }
}
