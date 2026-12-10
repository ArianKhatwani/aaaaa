package ru.diamondsmp.clans.manager;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Клановые территории: отдельная механика (не приват мира). Захват — присутствие в зоне
 * только одного клана-атакующего без защитников; удержание приносит награды.
 */
public final class ClanTerritoryManager {
    public record Def(String id, String name, String type, String world, double x, double z, double radius,
                      int captureSeconds, long rewardExp, long rewardBalance) {}

    private static final class State {
        volatile int owner;
        volatile long since;
        int captureClan;
        int progress;
        long holdSeconds;
    }

    private final DiamondClans plugin;
    private volatile Map<String, Def> defs = new LinkedHashMap<>();
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final Map<UUID, String> inside = new HashMap<>();
    private final Map<String, Long> expCooldown = new HashMap<>();
    private YamlConfiguration cfg = new YamlConfiguration();

    public ClanTerritoryManager(DiamondClans plugin) { this.plugin = plugin; }

    private File file() { return new File(plugin.getDataFolder(), "territories.yml"); }

    public void load() {
        if (!file().exists()) plugin.saveResource("territories.yml", false);
        cfg = YamlConfiguration.loadConfiguration(file());
        Map<String, Def> fresh = new LinkedHashMap<>();
        ConfigurationSection s = cfg.getConfigurationSection("territories");
        if (s != null) for (String id : s.getKeys(false)) {
            ConfigurationSection t = s.getConfigurationSection(id);
            if (t == null) continue;
            String type = t.getString("type", "NORMAL").toUpperCase();
            ConfigurationSection ti = cfg.getConfigurationSection("types." + type);
            if (ti == null) { plugin.getLogger().warning("territories.yml: неизвестный тип у " + id); continue; }
            String world = t.getString("world", Bukkit.getWorlds().isEmpty() ? "world" : Bukkit.getWorlds().get(0).getName());
            fresh.put(id, new Def(id, t.getString("name", id), type, world, t.getDouble("x"), t.getDouble("z"),
                    t.getDouble("radius", ti.getDouble("radius", 40)), t.getInt("capture-seconds", ti.getInt("capture-seconds", 120)),
                    t.getLong("reward-exp", ti.getLong("reward-exp", 0)), t.getLong("reward-balance", ti.getLong("reward-balance", 0))));
        }
        defs = fresh; // атомарная подмена: безопасно для чтения из асинхронного потока чата
    }

    public void init(ExtraRepository.Extra extra) {
        for (ExtraRepository.TerrRow r : extra.territories()) {
            if (plugin.clans().getClan(r.clanId()) == null) { plugin.extra().deleteTerritory(r.id()); continue; }
            State st = states.computeIfAbsent(r.id(), k -> new State());
            st.owner = r.clanId();
            st.since = r.since();
        }
    }

    public Collection<Def> defs() { return defs.values(); }
    public Def def(String id) { return defs.get(id); }

    public String typeName(String type) { return cfg.getString("types." + type + ".name", type); }
    public String typeColor(String type) { return cfg.getString("types." + type + ".color", "&7"); }

    public int ownerId(String id) {
        State s = states.get(id);
        return s == null ? 0 : s.owner;
    }

    public Clan owner(String id) { return plugin.clans().getClan(ownerId(id)); }

    public int countOwned(int clanId) {
        int n = 0;
        for (Def d : defs.values()) if (ownerId(d.id()) == clanId) n++;
        return n;
    }

    private int countOwnedOfType(int clanId, String type) {
        int n = 0;
        for (Def d : defs.values()) if (d.type().equals(type) && ownerId(d.id()) == clanId) n++;
        return n;
    }

    private boolean limitReached(int clanId, Def d) {
        int max = cfg.getInt("settings.max-per-clan", 3);
        if (countOwned(clanId) >= max) return true;
        int tl = cfg.getInt("type-limits." + d.type(), 0);
        return tl > 0 && countOwnedOfType(clanId, d.type()) >= tl;
    }

    public Def defAt(Location l) {
        for (Def d : defs.values()) {
            if (l.getWorld() == null || !l.getWorld().getName().equals(d.world())) continue;
            double dx = l.getX() - d.x(), dz = l.getZ() - d.z();
            if (dx * dx + dz * dz <= d.radius() * d.radius()) return d;
        }
        return null;
    }

    // ---------- администрирование ----------
    public boolean createDef(String id, String type, double radius, Location loc) {
        type = type.toUpperCase();
        if (cfg.getConfigurationSection("types." + type) == null || defs.containsKey(id) || !id.matches("[A-Za-z0-9_]{1,24}")) return false;
        String p = "territories." + id + ".";
        cfg.set(p + "name", id);
        cfg.set(p + "type", type);
        cfg.set(p + "world", loc.getWorld().getName());
        cfg.set(p + "x", Math.round(loc.getX()));
        cfg.set(p + "z", Math.round(loc.getZ()));
        if (radius > 0) cfg.set(p + "radius", radius);
        try { cfg.save(file()); } catch (Exception e) { plugin.getLogger().warning("Не удалось сохранить territories.yml: " + e); return false; }
        load();
        return true;
    }

    public boolean deleteDef(String id) {
        if (!defs.containsKey(id)) return false;
        cfg.set("territories." + id, null);
        try { cfg.save(file()); } catch (Exception e) { return false; }
        State st = states.remove(id);
        if (st != null) plugin.extra().deleteTerritory(id);
        load();
        return true;
    }

    public void setOwner(String id, Clan c) {
        State st = states.computeIfAbsent(id, k -> new State());
        if (c == null) { st.owner = 0; plugin.extra().deleteTerritory(id); }
        else { st.owner = c.id; st.since = System.currentTimeMillis(); plugin.extra().saveTerritory(id, c.id, st.since); }
        st.captureClan = 0;
        st.progress = 0;
    }

    public void onClanDisband(Clan c) {
        for (Map.Entry<String, State> e : states.entrySet()) {
            if (e.getValue().owner == c.id) { e.getValue().owner = 0; plugin.extra().deleteTerritory(e.getKey()); }
            if (e.getValue().captureClan == c.id) { e.getValue().captureClan = 0; e.getValue().progress = 0; }
        }
    }

    // ---------- игровой цикл (раз в секунду) ----------
    public void tick() {
        Map<UUID, String> now = new HashMap<>();
        boolean alliesCapture = cfg.getBoolean("settings.allies-can-capture", false);
        int minAtt = cfg.getInt("settings.min-attackers", 1);
        int interval = Math.max(10, cfg.getInt("settings.reward-interval-seconds", 600));

        for (Def d : defs.values()) {
            World w = Bukkit.getWorld(d.world());
            if (w == null) continue;
            State st = states.computeIfAbsent(d.id(), k -> new State());
            Map<Integer, List<Player>> present = new HashMap<>();
            double r2 = d.radius() * d.radius();
            for (Player p : w.getPlayers()) {
                if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) continue;
                Location l = p.getLocation();
                double dx = l.getX() - d.x(), dz = l.getZ() - d.z();
                if (dx * dx + dz * dz > r2) continue;
                now.put(p.getUniqueId(), d.id());
                ClanMember m = plugin.clans().getMember(p.getUniqueId());
                if (m != null) present.computeIfAbsent(m.clanId, k -> new ArrayList<>()).add(p);
            }

            // кто защищает: владелец и (если запрещено) его союзники
            List<Integer> attackers = new ArrayList<>();
            boolean defenderPresent = false;
            for (int cid : present.keySet()) {
                boolean defender = st.owner != 0 && (cid == st.owner || (!alliesCapture && plugin.diplomacy().isAlly(cid, st.owner)));
                if (defender) defenderPresent = true; else attackers.add(cid);
            }
            String coloredName = typeColor(d.type()) + d.name();
            if (attackers.size() == 1 && !defenderPresent && present.get(attackers.get(0)).size() >= minAtt) {
                int x = attackers.get(0);
                if (limitReached(x, d)) {
                    for (Player p : present.get(x)) p.sendActionBar(Messages.color(plugin.messages().raw("territory-limit", "max", String.valueOf(cfg.getInt("settings.max-per-clan", 3)))));
                } else {
                    if (st.captureClan != x) { st.captureClan = x; st.progress = 0; }
                    st.progress++;
                    Clan defOwner = plugin.clans().getClan(st.owner);
                    int need = d.captureSeconds() + (defOwner == null ? 0 : (int) plugin.upgrades().effect(defOwner, "territory-defense-seconds"));
                    int percent = Math.min(100, st.progress * 100 / Math.max(1, need));
                    Component bar = Messages.color(plugin.messages().raw("territory-capturing", "name", coloredName, "percent", String.valueOf(percent)));
                    for (Player p : present.get(x)) p.sendActionBar(bar);
                    if (st.progress >= need) capture(d, st, x);
                }
            } else if (!attackers.isEmpty() && (defenderPresent || attackers.size() > 1)) {
                Component msg = Messages.color(plugin.messages().raw("territory-contested", "name", coloredName));
                for (List<Player> l : present.values()) for (Player p : l) p.sendActionBar(msg);
            } else if (st.progress > 0) {
                st.progress = Math.max(0, st.progress - 2);
                if (st.progress == 0) st.captureClan = 0;
            }

            // награды и задания за удержание
            if (st.owner != 0) {
                st.holdSeconds++;
                Clan owner = plugin.clans().getClan(st.owner);
                if (owner != null) {
                    if (st.holdSeconds % 60 == 0 && present.containsKey(st.owner)) plugin.quests().progress(owner, "HOLD_TERRITORY", d.id(), 1);
                    if (st.holdSeconds % interval == 0) reward(owner, d);
                }
            }
        }

        // уведомления о входе/выходе
        for (Map.Entry<UUID, String> e : now.entrySet()) {
            if (e.getValue().equals(inside.get(e.getKey()))) continue;
            Player p = Bukkit.getPlayer(e.getKey());
            Def d = defs.get(e.getValue());
            if (p == null || d == null) continue;
            Clan o = owner(d.id());
            p.sendActionBar(Messages.color(plugin.messages().raw("territory-enter", "color", typeColor(d.type()), "name", d.name(),
                    "owner", o == null ? "&8никто" : o.color + o.tag)));
        }
        for (Map.Entry<UUID, String> e : inside.entrySet()) {
            if (now.containsKey(e.getKey())) continue;
            Player p = Bukkit.getPlayer(e.getKey());
            Def d = defs.get(e.getValue());
            if (p != null && d != null) p.sendActionBar(Messages.color(plugin.messages().raw("territory-leave", "color", typeColor(d.type()), "name", d.name())));
        }
        inside.clear();
        inside.putAll(now);
    }

    private void reward(Clan owner, Def d) {
        double mult = 1.0 + plugin.upgrades().effect(owner, "territory-reward-percent") / 100.0;
        long bal = Math.round(d.rewardBalance() * mult);
        long rexp = Math.round(d.rewardExp() * mult);
        if (bal > 0) owner.balance = Math.min(plugin.bank().capacity(owner), owner.balance + bal);
        plugin.clans().repo().saveClan(owner);
        if (rexp > 0) plugin.levels().addExp(owner, rexp, "TERRITORY");
        for (ClanMember m : plugin.clans().membersOf(owner)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, "territory-reward", "color", typeColor(d.type()), "name", d.name(),
                    "exp", String.valueOf(rexp), "balance", String.valueOf(bal));
        }
    }

    private void capture(Def d, State st, int newOwnerId) {
        Clan nc = plugin.clans().getClan(newOwnerId);
        if (nc == null) { st.captureClan = 0; st.progress = 0; return; }
        Clan old = plugin.clans().getClan(st.owner);
        st.owner = newOwnerId;
        st.since = System.currentTimeMillis();
        st.captureClan = 0;
        st.progress = 0;
        st.holdSeconds = 0;
        plugin.extra().saveTerritory(d.id(), newOwnerId, st.since);
        String color = typeColor(d.type());
        Bukkit.broadcast(plugin.messages().component("territory-captured", "clan", nc.color + nc.name, "color", color, "name", d.name()));
        plugin.clans().repo().addHistory(nc.id, "CAPTURE", "Захвачена территория " + d.name());
        if (old != null) {
            plugin.clans().repo().addHistory(old.id, "CAPTURE", "Потеряна территория " + d.name());
            for (ClanMember m : plugin.clans().membersOf(old)) {
                Player p = Bukkit.getPlayer(m.uuid);
                if (p != null) plugin.messages().send(p, "territory-lost", "color", color, "name", d.name());
            }
        }
        plugin.achievements().inc(nc, "territories_captured", 1);
        plugin.quests().progress(nc, "CAPTURE_TERRITORY", d.id(), 1);
        long expCd = cfg.getLong("settings.capture-exp-cooldown-seconds", 3600) * 1000L;
        String ck = newOwnerId + ":" + d.id();
        long nowMs = System.currentTimeMillis();
        long exp = cfg.getLong("settings.capture-exp", 0);
        if (old != null && exp > 0 && nowMs - expCooldown.getOrDefault(ck, 0L) >= expCd) {
            expCooldown.put(ck, nowMs);
            plugin.levels().addExp(nc, exp, "CAPTURE");
        }
    }
}
