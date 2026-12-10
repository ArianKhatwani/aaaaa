package ru.diamondsmp.clans.manager;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Статистика убийств и опыт за PvP с защитой от фарма. */
public final class ClanStatsManager implements Listener {
    private final DiamondClans plugin;
    private final Map<String, Deque<Long>> pairKills = new HashMap<>();
    private final Map<Integer, long[]> clanWindow = new HashMap<>(); // [windowStart, expGained]

    public ClanStatsManager(DiamondClans plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        ClanManager cm = plugin.clans();
        ClanMember km = cm.getMember(killer.getUniqueId());
        if (km == null) return;
        ClanMember vm = cm.getMember(victim.getUniqueId());
        var cfg = plugin.getConfig();
        if (vm == null && cfg.getBoolean("exp.require-victim-clan", true)) return;
        if (vm != null && vm.clanId == km.clanId) return;

        if (cfg.getBoolean("exp.anti-farm.block-same-ip", true)
                && killer.getAddress() != null && victim.getAddress() != null
                && killer.getAddress().getAddress().equals(victim.getAddress().getAddress())) {
            plugin.messages().send(killer, "exp-gain-farm");
            return;
        }

        long now = System.currentTimeMillis();
        String key = killer.getUniqueId() + ":" + victim.getUniqueId();
        Deque<Long> dq = pairKills.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!dq.isEmpty() && now - dq.peekFirst() > 3_600_000L) dq.pollFirst();
        long cooldown = cfg.getLong("exp.anti-farm.same-victim-cooldown-seconds", 900) * 1000L;
        int maxPerHour = cfg.getInt("exp.anti-farm.max-kills-per-victim-per-hour", 2);
        if (!dq.isEmpty() && now - dq.peekLast() < cooldown || dq.size() >= maxPerHour) {
            plugin.messages().send(killer, "exp-gain-farm");
            return;
        }
        dq.addLast(now);

        Clan clan = cm.getClan(km.clanId);
        if (clan == null) return;
        long exp = cfg.getLong("exp.pvp-kill", 25);
        exp = Math.round(exp * (1.0 + plugin.upgrades().effect(clan, "pvp-exp-percent") / 100.0));
        long cap = cfg.getLong("exp.anti-farm.max-pvp-exp-per-clan-per-hour", 1500);
        long[] w = clanWindow.computeIfAbsent(clan.id, k -> new long[]{now, 0});
        if (now - w[0] > 3_600_000L) { w[0] = now; w[1] = 0; }
        if (w[1] + exp > cap) exp = Math.max(0, cap - w[1]);
        w[1] += exp;

        clan.kills++;
        cm.repo().saveClan(clan);
        plugin.quests().progress(clan, "KILL_PLAYERS", null, 1);
        plugin.achievements().check(clan);
        if (exp > 0) plugin.levels().addExp(clan, exp, "PVP");
    }

    /** Очистка устаревших записей (вызывается по таймеру). */
    public void cleanup() {
        long now = System.currentTimeMillis();
        pairKills.values().removeIf(d -> d.isEmpty() || now - d.peekLast() > 3_600_000L);
        clanWindow.values().removeIf(w -> now - w[0] > 3_600_000L);
    }
}
