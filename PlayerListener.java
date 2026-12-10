package ru.diamondsmp.clans.listener;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

public final class PlayerListener implements Listener {
    private final DiamondClans plugin;

    public PlayerListener(DiamondClans plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        ClanMember m = plugin.clans().getMember(p.getUniqueId());
        if (m != null && !m.name.equals(p.getName())) {
            m.name = p.getName();
            plugin.clans().repo().saveMember(m);
        }
        plugin.tab().apply(p);
        if (m != null && plugin.getConfig().getBoolean("cosmetics.leader-join-message", true)) {
            Clan c = plugin.clans().getClan(m.clanId);
            if (c != null && c.leader.equals(p.getUniqueId())) {
                String s = plugin.placeholders().apply(p, plugin.getConfig().getString("cosmetics.leader-join-format", ""));
                Bukkit.broadcast(Messages.color(s));
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        plugin.tab().remove(e.getPlayer());
        plugin.clans().clearInvite(e.getPlayer().getUniqueId());
    }
}
