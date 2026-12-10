package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Союзники / нейтральные / враги. Отношения симметричны для союза, враг объявляется односторонне. */
public final class ClanDiplomacyManager {
    public enum Relation { ALLY, ENEMY, NEUTRAL }

    private record Rel(Relation type, int by, long since) {}
    private record Req(int from, long expires) {}

    private final DiamondClans plugin;
    private final Map<Long, Rel> relations = new ConcurrentHashMap<>();
    private final Map<Integer, Req> requests = new ConcurrentHashMap<>();
    private final Map<Integer, Long> lastChange = new ConcurrentHashMap<>();

    public ClanDiplomacyManager(DiamondClans plugin) { this.plugin = plugin; }

    private static long key(int a, int b) {
        int lo = Math.min(a, b), hi = Math.max(a, b);
        return ((long) lo << 32) | (hi & 0xffffffffL);
    }

    public void init(ExtraRepository.Extra extra) {
        for (ExtraRepository.RelRow r : extra.relations()) {
            if (plugin.clans().getClan(r.a()) == null || plugin.clans().getClan(r.b()) == null) continue;
            try { relations.put(key(r.a(), r.b()), new Rel(Relation.valueOf(r.type().split(":")[0]), r.type().contains(":") ? Integer.parseInt(r.type().split(":")[1]) : r.a(), r.since())); }
            catch (Exception ignored) { }
        }
    }

    public Relation relation(int a, int b) {
        if (a == b) return Relation.ALLY;
        Rel r = relations.get(key(a, b));
        return r == null ? Relation.NEUTRAL : r.type();
    }

    public int allyLimit(Clan c) {
        return plugin.getConfig().getInt("diplomacy.max-allies", 3) + (int) plugin.upgrades().effect(c, "ally-slots");
    }

    public boolean isAlly(int a, int b) { return a != b && relation(a, b) == Relation.ALLY; }

    public List<Clan> related(Clan c, Relation type) {
        List<Clan> out = new ArrayList<>();
        for (Clan o : plugin.clans().allClans()) if (o.id != c.id && relation(c.id, o.id) == type) out.add(o);
        out.sort(Comparator.comparing(x -> x.name.toLowerCase()));
        return out;
    }

    private void set(Clan a, Clan b, Relation type, int by) {
        long now = System.currentTimeMillis();
        int lo = Math.min(a.id, b.id), hi = Math.max(a.id, b.id);
        if (type == Relation.NEUTRAL) {
            relations.remove(key(a.id, b.id));
            plugin.extra().deleteRelation(lo, hi);
        } else {
            relations.put(key(a.id, b.id), new Rel(type, by, now));
            plugin.extra().saveRelation(lo, hi, type.name() + ":" + by, now);
        }
    }

    private Result checkActor(Player p, Clan target) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_diplomacy")) return Result.fail("no-permission");
        if (me.clanId == target.id) return Result.fail("diplo-self");
        long cd = plugin.getConfig().getLong("diplomacy.change-cooldown-seconds", 600) * 1000L;
        Long last = lastChange.get(me.clanId);
        if (last != null && System.currentTimeMillis() - last < cd)
            return Result.fail("diplo-cooldown", "seconds", String.valueOf(cd / 1000));
        if (plugin.wars().isAtWar(me.clanId, target.id)) return Result.fail("diplo-in-war");
        return Result.ok();
    }

    private void notifyClan(Clan c, String key, String... kv) {
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, key, kv);
        }
    }

    public Result requestAlly(Player p, Clan target) {
        Result r = checkActor(p, target);
        if (!r.success()) return r;
        Clan mine = plugin.clans().getClanOf(p.getUniqueId());
        if (isAlly(mine.id, target.id)) return Result.fail("diplo-already-ally");
        if (related(mine, Relation.ALLY).size() >= allyLimit(mine) || related(target, Relation.ALLY).size() >= allyLimit(target))
            return Result.fail("diplo-ally-limit", "max", String.valueOf(allyLimit(mine)));
        long ttl = plugin.getConfig().getLong("diplomacy.request-expire-seconds", 300) * 1000L;
        requests.put(target.id, new Req(mine.id, System.currentTimeMillis() + ttl));
        for (ClanMember m : plugin.clans().membersOf(target)) {
            Player o = Bukkit.getPlayer(m.uuid);
            if (o != null && plugin.roles().has(m, "manage_diplomacy")) plugin.messages().send(o, "diplo-request-received", "name", mine.name);
        }
        plugin.messages().send(p, "diplo-request-sent", "name", target.name);
        return Result.ok();
    }

    public Result acceptAlly(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_diplomacy")) return Result.fail("no-permission");
        Req req = requests.remove(me.clanId);
        if (req == null || req.expires() < System.currentTimeMillis()) return Result.fail("diplo-no-request");
        Clan from = plugin.clans().getClan(req.from());
        Clan mine = plugin.clans().getClan(me.clanId);
        if (from == null || mine == null) return Result.fail("diplo-no-request");
        if (related(mine, Relation.ALLY).size() >= allyLimit(mine) || related(from, Relation.ALLY).size() >= allyLimit(from))
            return Result.fail("diplo-ally-limit", "max", String.valueOf(allyLimit(mine)));
        if (plugin.wars().isAtWar(mine.id, from.id)) return Result.fail("diplo-in-war");
        set(mine, from, Relation.ALLY, mine.id);
        long now = System.currentTimeMillis();
        lastChange.put(mine.id, now);
        lastChange.put(from.id, now);
        plugin.clans().repo().addHistory(mine.id, "DIPLOMACY", "Союз с кланом " + from.name);
        plugin.clans().repo().addHistory(from.id, "DIPLOMACY", "Союз с кланом " + mine.name);
        notifyClan(mine, "diplo-ally-made", "name", from.name);
        notifyClan(from, "diplo-ally-made", "name", mine.name);
        return Result.ok();
    }

    public Result denyAlly(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_diplomacy")) return Result.fail("no-permission");
        Req req = requests.remove(me.clanId);
        if (req == null) return Result.fail("diplo-no-request");
        Clan from = plugin.clans().getClan(req.from());
        Clan mine = plugin.clans().getClan(me.clanId);
        if (from != null && mine != null) notifyClan(from, "diplo-ally-denied", "name", mine.name);
        return Result.ok();
    }

    public Result setEnemy(Player p, Clan target) {
        Result r = checkActor(p, target);
        if (!r.success()) return r;
        Clan mine = plugin.clans().getClanOf(p.getUniqueId());
        set(mine, target, Relation.ENEMY, mine.id);
        lastChange.put(mine.id, System.currentTimeMillis());
        plugin.clans().repo().addHistory(mine.id, "DIPLOMACY", "Клан " + target.name + " объявлен врагом");
        plugin.clans().repo().addHistory(target.id, "DIPLOMACY", "Клан " + mine.name + " объявил вас врагом");
        notifyClan(mine, "diplo-set-enemy", "name", target.name);
        return Result.ok();
    }

    public Result setNeutral(Player p, Clan target) {
        Result r = checkActor(p, target);
        if (!r.success()) return r;
        Clan mine = plugin.clans().getClanOf(p.getUniqueId());
        set(mine, target, Relation.NEUTRAL, mine.id);
        lastChange.put(mine.id, System.currentTimeMillis());
        plugin.clans().repo().addHistory(mine.id, "DIPLOMACY", "Нейтралитет с кланом " + target.name);
        plugin.clans().repo().addHistory(target.id, "DIPLOMACY", "Клан " + mine.name + " установил нейтралитет");
        notifyClan(mine, "diplo-set-neutral", "name", target.name);
        notifyClan(target, "diplo-set-neutral", "name", mine.name);
        return Result.ok();
    }

    public void onClanDisband(Clan c) {
        relations.keySet().removeIf(k -> (k >> 32) == c.id || (int) (k & 0xffffffffL) == c.id);
        requests.remove(c.id);
        requests.values().removeIf(r -> r.from() == c.id);
        lastChange.remove(c.id);
    }

    public int onlineCount(Clan c) {
        int n = 0;
        for (ClanMember m : plugin.clans().membersOf(c)) if (Bukkit.getPlayer(m.uuid) != null) n++;
        return n;
    }
}
