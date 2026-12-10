package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;
import ru.diamondsmp.clans.model.War;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Клановые войны: NORMAL (убийства), CAPTURE (контроль территорий), SIEGE (крепость), RESOURCE (ресурсная территория).
 * Состояние хранится в БД с абсолютными временами — активные войны восстанавливаются после рестарта.
 */
public final class ClanWarManager implements Listener {
    public static final List<String> FORMATS = List.of("NORMAL", "CAPTURE", "SIEGE", "RESOURCE");

    private record Pending(int from, int to, String format, String territory, long expires) {}

    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();
    private final Map<Integer, War> wars = new ConcurrentHashMap<>();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>(); // по id клана-цели
    private final Map<String, Long> lastEnd = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> killLog = new HashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);

    public ClanWarManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "wars.yml");
        if (!f.exists()) plugin.saveResource("wars.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
    }

    public void init(ExtraRepository.Extra extra, Map<String, Long> ends) {
        nextId.set(extra.maxWarId() + 1);
        lastEnd.putAll(ends);
        for (War w : extra.activeWars()) {
            if (plugin.clans().getClan(w.clanA) == null || plugin.clans().getClan(w.clanB) == null) {
                w.state = "ENDED";
                plugin.extra().saveWar(w);
                continue;
            }
            w.nextChestAt = System.currentTimeMillis() + cfg.getLong("chests.interval-minutes", 10) * 60_000L;
            wars.put(w.id, w);
        }
        try {
            for (ExtraRepository.SupporterRow r : plugin.extra().loadSupporters()) {
                War w = wars.get(r.warId());
                if (w != null && plugin.clans().getClan(r.clanId()) != null) w.supporters.put(r.clanId(), r.sideId());
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Не удалось загрузить союзников в войнах: " + e);
        }
    }

    private static String key(int a, int b) { return Math.min(a, b) + ":" + Math.max(a, b); }

    public Collection<War> activeWars() { return wars.values(); }

    public War warOf(int clanId) {
        for (War w : wars.values()) if (w.involves(clanId)) return w;
        return null;
    }

    public boolean isAtWar(int a, int b) {
        for (War w : wars.values()) if (w.involves(a) && w.involves(b)) return true;
        return false;
    }

    private int concurrent(int clanId) {
        int n = 0;
        for (War w : wars.values()) if (w.involves(clanId)) n++;
        return n;
    }

    private void notifyClan(Clan c, String key, String... kv) {
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, key, kv);
        }
    }

    private boolean formatTerritoryOk(String format, ClanTerritoryManager.Def d) {
        return switch (format) {
            case "SIEGE" -> d.type().equals("WAR") || d.type().equals("ELITE") || d.type().equals("LEGENDARY");
            case "RESOURCE" -> d.type().equals("RESOURCE");
            default -> true;
        };
    }

    private List<String> eligible(String format) {
        return plugin.territories().defs().stream().filter(d -> formatTerritoryOk(format, d)).map(ClanTerritoryManager.Def::id).collect(Collectors.toList());
    }

    // ---------- объявление и ответ ----------
    public Result declare(Player p, String targetName, String formatArg, String territoryArg) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "declare_war")) return Result.fail("no-permission");
        Clan mine = plugin.clans().getClan(me.clanId);
        Clan target = plugin.clans().findClan(targetName);
        if (target == null) return Result.fail("clan-not-found", "name", targetName);
        if (target.id == mine.id) return Result.fail("war-self");
        if (plugin.diplomacy().isAlly(mine.id, target.id)) return Result.fail("war-ally");
        String format = formatArg == null ? "NORMAL" : formatArg.toUpperCase();
        if (!FORMATS.contains(format)) return Result.fail("war-format-invalid");
        int minMembers = cfg.getInt("settings.min-members-per-clan", 1);
        if (plugin.clans().membersOf(mine).size() < minMembers || plugin.clans().membersOf(target).size() < minMembers)
            return Result.fail("war-members-small", "min", String.valueOf(minMembers));
        int maxC = cfg.getInt("settings.max-concurrent-wars-per-clan", 1);
        if (concurrent(mine.id) >= maxC || concurrent(target.id) >= maxC) return Result.fail("war-busy");
        long cdMs = cfg.getLong("settings.cooldown-between-same-clans-minutes", 60) * 60_000L;
        long last = lastEnd.getOrDefault(key(mine.id, target.id), 0L);
        if (last > 0 && System.currentTimeMillis() - last < cdMs)
            return Result.fail("war-cooldown", "minutes", String.valueOf((cdMs - (System.currentTimeMillis() - last)) / 60_000L + 1));
        String territory = "";
        if (format.equals("SIEGE") || format.equals("RESOURCE")) {
            List<String> el = eligible(format);
            if (territoryArg != null) {
                var d = plugin.territories().def(territoryArg);
                if (d == null || !formatTerritoryOk(format, d)) return Result.fail("war-territory-invalid", "list", String.join(", ", el));
                territory = d.id();
            } else if (!el.isEmpty()) territory = el.get(0);
            else return Result.fail("war-territory-invalid", "list", "—");
        } else if (format.equals("CAPTURE") && plugin.territories().defs().isEmpty()) {
            return Result.fail("war-territory-invalid", "list", "—");
        }
        long ttl = cfg.getLong("settings.request-expire-seconds", 300) * 1000L;
        pending.put(target.id, new Pending(mine.id, target.id, format, territory, System.currentTimeMillis() + ttl));
        for (ClanMember m : plugin.clans().membersOf(target)) {
            Player o = Bukkit.getPlayer(m.uuid);
            if (o != null && plugin.roles().has(m, "accept_war"))
                plugin.messages().send(o, "war-incoming", "name", mine.name, "format", format);
        }
        plugin.messages().send(p, "war-declared", "name", target.name);
        return Result.ok();
    }

    public Result accept(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "accept_war")) return Result.fail("no-permission");
        Pending pd = pending.remove(me.clanId);
        if (pd == null || pd.expires() < System.currentTimeMillis()) return Result.fail("war-no-pending");
        Clan a = plugin.clans().getClan(pd.from()), b = plugin.clans().getClan(pd.to());
        if (a == null || b == null) return Result.fail("war-no-pending");
        int maxC = cfg.getInt("settings.max-concurrent-wars-per-clan", 1);
        if (concurrent(a.id) >= maxC || concurrent(b.id) >= maxC) return Result.fail("war-busy");
        start(a, b, pd.format(), pd.territory(), cfg.getLong("settings.preparation-seconds", 300));
        return Result.ok();
    }

    public Result deny(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "accept_war")) return Result.fail("no-permission");
        Pending pd = pending.remove(me.clanId);
        if (pd == null) return Result.fail("war-no-pending");
        Clan from = plugin.clans().getClan(pd.from());
        Clan mine = plugin.clans().getClan(me.clanId);
        if (from != null && mine != null) notifyClan(from, "war-denied", "name", mine.name);
        return Result.ok();
    }

    public boolean hasPending(int clanId) {
        Pending pd = pending.get(clanId);
        return pd != null && pd.expires() >= System.currentTimeMillis();
    }

    /** Старт войны (в т.ч. администратором). */
    public War start(Clan a, Clan b, String format, String territory, long prepSeconds) {
        long now = System.currentTimeMillis();
        long prepEnd = now + prepSeconds * 1000L;
        long end = prepEnd + cfg.getLong("settings.duration-minutes", 60) * 60_000L;
        War w = new War(nextId.getAndIncrement(), a.id, b.id, a.name, b.name, format, prepSeconds > 0 ? "PREP" : "ACTIVE",
                territory, prepEnd, end, 0, 0, 0, now);
        w.lastCaptureTick = prepEnd;
        w.nextChestAt = prepEnd + cfg.getLong("chests.interval-minutes", 10) * 60_000L;
        wars.put(w.id, w);
        plugin.extra().saveWar(w);
        plugin.clans().repo().addHistory(a.id, "WAR", "Война с кланом " + b.name + " (" + format + ")");
        plugin.clans().repo().addHistory(b.id, "WAR", "Война с кланом " + a.name + " (" + format + ")");
        String[] kv = {"a", a.color + a.name, "b", b.color + b.name, "seconds", String.valueOf(prepSeconds), "format", format};
        notifyClan(a, "war-started-prep", kv);
        notifyClan(b, "war-started-prep", kv);
        if (cfg.getBoolean("settings.notify-allies", true)) {
            for (Clan al : plugin.diplomacy().related(a, ClanDiplomacyManager.Relation.ALLY)) notifyClan(al, "war-ally-notify", "ally", a.name, "enemy", b.name);
            for (Clan al : plugin.diplomacy().related(b, ClanDiplomacyManager.Relation.ALLY)) notifyClan(al, "war-ally-notify", "ally", b.name, "enemy", a.name);
        }
        return w;
    }

    public Result surrender(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "declare_war")) return Result.fail("no-permission");
        War w = warOf(me.clanId);
        if (w == null) return Result.fail("war-not-in");
        long minMs = cfg.getLong("settings.surrender-min-active-minutes", 5) * 60_000L;
        long since = System.currentTimeMillis() - w.prepEnd;
        if (w.state.equals("PREP") || since < minMs)
            return Result.fail("war-surrender-early", "minutes", String.valueOf(Math.max(1, (minMs - Math.max(0, since)) / 60_000L + 1)));
        Clan mine = plugin.clans().getClan(me.clanId);
        Clan other = plugin.clans().getClan(w.opponent(me.clanId));
        if (other != null && mine != null) notifyClan(other, "war-surrendered", "name", mine.name);
        finish(w, w.opponent(me.clanId));
        return Result.ok();
    }

    public void onClanDisband(Clan c) {
        pending.remove(c.id);
        pending.values().removeIf(x -> x.from() == c.id);
        for (War sw : wars.values()) {
            if (sw.supporters.remove(c.id) != null) plugin.extra().deleteSupporter(sw.id, c.id);
        }
        War w = warOf(c.id);
        if (w != null) finish(w, w.opponent(c.id));
    }

    // ---------- союзники на стороне воюющих ----------
    public Result join(Player p, String principalName) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "declare_war")) return Result.fail("no-permission");
        Clan mine = plugin.clans().getClan(me.clanId);
        Clan target = plugin.clans().findClan(principalName);
        if (mine == null || target == null) return Result.fail("clan-not-found", "name", principalName);
        War w = warOf(target.id);
        if (w == null) return Result.fail("war-join-no-war");
        if (warOf(mine.id) != null || w.sideOf(mine.id) != 0) return Result.fail("war-join-busy");
        int other = w.opponent(target.id);
        if (!plugin.diplomacy().isAlly(mine.id, target.id) || plugin.diplomacy().isAlly(mine.id, other)) return Result.fail("war-join-not-ally");
        int max = cfg.getInt("supporters.max-per-side", 2);
        long onSide = w.supporters.values().stream().filter(s -> s == target.id).count();
        if (onSide >= max) return Result.fail("war-join-limit", "max", String.valueOf(max));
        w.supporters.put(mine.id, target.id);
        plugin.extra().saveSupporter(w.id, mine.id, target.id);
        plugin.clans().repo().addHistory(mine.id, "WAR", "Вступили в войну на стороне клана " + target.name);
        for (int cid : new int[]{w.clanA, w.clanB, mine.id}) {
            Clan cc = plugin.clans().getClan(cid);
            if (cc != null) notifyClan(cc, "war-join-done", "name", mine.name, "side", target.name);
        }
        return Result.ok();
    }

    // ---------- игровой цикл (раз в секунду) ----------
    public void tick() {
        long now = System.currentTimeMillis();
        pending.values().removeIf(p -> p.expires() < now);
        for (War w : new ArrayList<>(wars.values())) {
            if (w.state.equals("PREP") && now >= w.prepEnd) {
                w.state = "ACTIVE";
                w.lastCaptureTick = now;
                plugin.extra().saveWar(w);
                Clan a = plugin.clans().getClan(w.clanA), b = plugin.clans().getClan(w.clanB);
                if (a != null && b != null) {
                    String[] kv = {"a", a.color + a.name, "b", b.color + b.name};
                    notifyClan(a, "war-active", kv);
                    notifyClan(b, "war-active", kv);
                }
            }
            if (!w.state.equals("ACTIVE")) continue;
            if (cfg.getBoolean("chests.enabled", true) && w.chestLoc == null && now >= w.nextChestAt && chestTerritory(w) != null) spawnChest(w);
            long finalMs = cfg.getLong("final-battle.minutes", 5) * 60_000L;
            if (finalMs > 0 && !w.finalAnnounced && now >= w.endTs - finalMs) {
                w.finalAnnounced = true;
                for (int cid : participantsClans(w)) {
                    Clan c = plugin.clans().getClan(cid);
                    if (c != null) notifyClan(c, "war-final-battle", "mult", String.valueOf(cfg.getInt("final-battle.kill-multiplier", 2)));
                }
            }
            long interval = cfg.getLong("points.capture-interval-seconds", 30) * 1000L;
            if (!w.format.equals("NORMAL") && now - w.lastCaptureTick >= interval) {
                w.lastCaptureTick = now;
                scoreTerritories(w);
            }
            int toWin = cfg.getInt("settings.score-to-win", 100);
            if (toWin > 0 && (w.scoreA >= toWin || w.scoreB >= toWin)) finish(w, -1);
            else if (now >= w.endTs) finish(w, -1);
        }
    }

    private void scoreTerritories(War w) {
        int per = cfg.getInt("points.per-territory-per-interval", 1);
        Collection<ClanTerritoryManager.Def> list;
        if (w.format.equals("CAPTURE")) list = plugin.territories().defs();
        else {
            var d = plugin.territories().def(w.territory);
            list = d == null ? List.of() : List.of(d);
        }
        for (var d : list) {
            int owner = plugin.territories().ownerId(d.id());
            if (owner == w.clanA || owner == w.clanB) addPoints(w, owner, per);
        }
    }

    private void addPoints(War w, int clanId, int pts) {
        w.addScore(clanId, pts);
        Clan c = plugin.clans().getClan(clanId);
        if (c != null) plugin.quests().progress(c, "WAR_POINTS", null, pts);
    }

    // ---------- убийства ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        ClanMember km = plugin.clans().getMember(killer.getUniqueId());
        ClanMember vm = plugin.clans().getMember(victim.getUniqueId());
        if (km == null || vm == null || km.clanId == vm.clanId) return;
        War w = null;
        int ks = 0;
        for (War cand : wars.values()) {
            if (!cand.state.equals("ACTIVE")) continue;
            int a1 = cand.sideOf(km.clanId), v1 = cand.sideOf(vm.clanId);
            if (a1 != 0 && v1 != 0 && a1 != v1) { w = cand; ks = a1; break; }
        }
        if (w == null) return;
        if (killer.getAddress() != null && victim.getAddress() != null
                && killer.getAddress().getAddress().equals(victim.getAddress().getAddress())) return;

        Set<UUID> parts = w.participants(ks);
        int cap = cfg.getInt("settings.max-participants", 10);
        if (!parts.contains(killer.getUniqueId())) {
            if (parts.size() >= cap) { plugin.messages().send(killer, "war-participant-limit"); return; }
            parts.add(killer.getUniqueId());
        }
        long now = System.currentTimeMillis();
        String lk = w.id + ":" + killer.getUniqueId() + ":" + victim.getUniqueId();
        Deque<Long> dq = killLog.computeIfAbsent(lk, k -> new ArrayDeque<>());
        long cd = cfg.getLong("anti-farm.same-victim-cooldown-seconds", 120) * 1000L;
        int maxKills = cfg.getInt("anti-farm.max-kills-per-victim", 3);
        if ((!dq.isEmpty() && now - dq.peekLast() < cd) || dq.size() >= maxKills) {
            plugin.messages().send(killer, "exp-gain-farm");
            return;
        }
        dq.addLast(now);
        Clan killerClan = plugin.clans().getClan(km.clanId);
        int pts = cfg.getInt("points.kill", 3) + (killerClan == null ? 0 : (int) plugin.upgrades().effect(killerClan, "war-kill-bonus"));
        long finalMs = cfg.getLong("final-battle.minutes", 5) * 60_000L;
        if (finalMs > 0 && now >= w.endTs - finalMs) pts *= Math.max(1, cfg.getInt("final-battle.kill-multiplier", 2));
        addPoints(w, ks, pts);
        if (ks != km.clanId && killerClan != null) plugin.quests().progress(killerClan, "WAR_POINTS", null, pts);
        plugin.messages().send(killer, "war-kill-point", "points", String.valueOf(pts), "victim", victim.getName(), "score", String.valueOf(w.score(ks)));
    }

    // ---------- военные сундуки ----------
    private ClanTerritoryManager.Def chestTerritory(War w) {
        if (!w.territory.isEmpty()) return plugin.territories().def(w.territory);
        if (w.format.equals("CAPTURE")) return plugin.territories().defs().stream().findFirst().orElse(null);
        return null;
    }

    private void spawnChest(War w) {
        var d = chestTerritory(w);
        if (d == null) return;
        World world = Bukkit.getWorld(d.world());
        if (world == null) return;
        Random rnd = new Random();
        for (int i = 0; i < 15; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2, dist = Math.sqrt(rnd.nextDouble()) * d.radius() * 0.6;
            int x = (int) Math.round(d.x() + Math.cos(ang) * dist), z = (int) Math.round(d.z() + Math.sin(ang) * dist);
            int y = world.getHighestBlockYAt(x, z) + 1;
            Material below = world.getBlockAt(x, y - 1, z).getType();
            if (below == Material.WATER || below == Material.LAVA || !world.getBlockAt(x, y, z).getType().isAir()) continue;
            world.getBlockAt(x, y, z).setType(Material.CHEST);
            w.chestLoc = world.getBlockAt(x, y, z).getLocation();
            for (int cid : participantsClans(w)) {
                Clan c = plugin.clans().getClan(cid);
                if (c != null) notifyClan(c, "war-chest-spawn", "name", d.name(), "x", String.valueOf(x), "z", String.valueOf(z));
            }
            return;
        }
    }

    private Set<Integer> participantsClans(War w) {
        Set<Integer> s = new HashSet<>(w.supporters.keySet());
        s.add(w.clanA);
        s.add(w.clanB);
        return s;
    }

    private void removeChest(War w) {
        Location l = w.chestLoc;
        w.chestLoc = null;
        if (l != null && l.getBlock().getType() == Material.CHEST) l.getBlock().setType(Material.AIR);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onChestOpen(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        Location at = e.getClickedBlock().getLocation();
        for (War w : wars.values()) {
            if (w.chestLoc == null || !w.chestLoc.equals(at)) continue;
            e.setCancelled(true);
            Player p = e.getPlayer();
            ClanMember m = plugin.clans().getMember(p.getUniqueId());
            int side = m == null ? 0 : w.sideOf(m.clanId);
            if (side == 0 || !w.state.equals("ACTIVE")) { plugin.messages().send(p, "war-chest-foreign"); return; }
            removeChest(w);
            w.nextChestAt = System.currentTimeMillis() + cfg.getLong("chests.interval-minutes", 10) * 60_000L;
            int pts = cfg.getInt("chests.reward-points", 5);
            addPoints(w, side, pts);
            for (String spec : cfg.getStringList("chests.items")) {
                String[] parts = spec.split(":");
                Material mat = Material.matchMaterial(parts[0]);
                if (mat == null) continue;
                int amt = 1;
                try { if (parts.length > 1) amt = Math.max(1, Math.min(64, Integer.parseInt(parts[1]))); } catch (NumberFormatException ignored) { }
                for (ItemStack rest : p.getInventory().addItem(new ItemStack(mat, amt)).values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
            }
            Clan oc = plugin.clans().getClan(m.clanId);
            for (int cid : participantsClans(w)) {
                Clan c = plugin.clans().getClan(cid);
                if (c != null) notifyClan(c, "war-chest-opened", "clan", oc == null ? "?" : oc.color + oc.name, "points", String.valueOf(pts));
            }
            return;
        }
    }

    // ---------- завершение ----------
    /** winnerId: id клана-победителя, 0 — ничья, -1 — определить по очкам. */
    public void finish(War w, int winnerId) {
        if (w.state.equals("ENDED")) return; // защита от повторной награды
        int winner = winnerId;
        if (winner == -1) winner = w.scoreA > w.scoreB ? w.clanA : w.scoreB > w.scoreA ? w.clanB : 0;
        w.state = "ENDED";
        w.winner = winner;
        w.endTs = System.currentTimeMillis();
        removeChest(w);
        wars.remove(w.id);
        killLog.keySet().removeIf(k -> k.startsWith(w.id + ":"));
        plugin.extra().saveWar(w);
        lastEnd.put(key(w.clanA, w.clanB), w.endTs);

        Clan a = plugin.clans().getClan(w.clanA), b = plugin.clans().getClan(w.clanB);
        if (a == null || b == null) return;
        String[] kv = {"a", a.color + a.name, "b", b.color + b.name, "sa", String.valueOf(w.scoreA), "sb", String.valueOf(w.scoreB)};
        a.warPoints += w.scoreA;
        b.warPoints += w.scoreB;
        if (winner == 0) {
            long exp = cfg.getLong("rewards.draw-exp", 0);
            plugin.levels().addExp(a, exp, "WAR");
            plugin.levels().addExp(b, exp, "WAR");
            Bukkit.broadcast(plugin.messages().component("war-draw", kv));
        } else {
            Clan win = winner == a.id ? a : b;
            Clan lose = win == a ? b : a;
            win.wins++;
            lose.losses++;
            win.warPoints += cfg.getInt("rewards.winner-war-points", 0) + (int) plugin.upgrades().effect(win, "war-win-points");
            long bal = cfg.getLong("rewards.winner-balance", 0);
            if (bal > 0) win.balance = Math.min(plugin.bank().capacity(win), win.balance + bal);
            plugin.levels().addExp(win, cfg.getLong("rewards.winner-exp", 0), "WAR");
            plugin.levels().addExp(lose, cfg.getLong("rewards.loser-exp", 0), "WAR");
            plugin.achievements().inc(win, "wars_won", 1);
            for (ClanMember wm : plugin.clans().membersOf(win)) {
                Player wp = Bukkit.getPlayer(wm.uuid);
                if (wp != null) plugin.cosmetics().play(wp, win, 50);
            }
            plugin.quests().progress(win, "WIN_WARS", null, 1);
            String[] kv2 = Arrays.copyOf(kv, kv.length + 2);
            kv2[kv.length] = "winner";
            kv2[kv.length + 1] = win.color + win.name;
            Bukkit.broadcast(plugin.messages().component("war-ended", kv2));
            plugin.clans().repo().addHistory(win.id, "WAR", "Победа в войне над кланом " + lose.name + " (" + w.scoreA + ":" + w.scoreB + ")");
            plugin.clans().repo().addHistory(lose.id, "WAR", "Поражение в войне от клана " + win.name);
        }
        if (winner != 0) {
            long sExp = cfg.getLong("supporters.supporter-exp", 0);
            for (Map.Entry<Integer, Integer> en : w.supporters.entrySet()) {
                Clan sc = plugin.clans().getClan(en.getKey());
                if (sc == null || en.getValue() != winner) continue;
                if (sExp > 0) plugin.levels().addExp(sc, sExp, "WAR");
                notifyClan(sc, "war-supporter-reward", "exp", String.valueOf(sExp));
            }
        }
        plugin.extra().deleteSupporters(w.id);
        plugin.clans().repo().saveClan(a);
        plugin.clans().repo().saveClan(b);
        plugin.achievements().check(a);
        plugin.achievements().check(b);
    }

    public String timeLeft(War w) {
        long ms = (w.state.equals("PREP") ? w.prepEnd : w.endTs) - System.currentTimeMillis();
        long s = Math.max(0, ms / 1000);
        return (s / 60) + " мин " + (s % 60) + " с";
    }
}
