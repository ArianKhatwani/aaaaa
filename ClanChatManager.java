package ru.diamondsmp.clans.manager;

import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.ClanMember;

/** Клан в чате: [TAG] Player: сообщение. */
public final class ClanChatManager implements Listener {
    private final DiamondClans plugin;

    public ClanChatManager(DiamondClans plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!plugin.getConfig().getBoolean("chat.enabled", true)) return;
        Player p = e.getPlayer();
        ClanMember m = plugin.clans().getMember(p.getUniqueId());
        String fmt;
        if (m == null) {
            fmt = plugin.getConfig().getString("chat.no-clan-format", "&f%player_name%&7: &f");
        } else if (m.roleId.equals(plugin.roles().leaderRoleId())) {
            fmt = plugin.getConfig().getString("chat.format-leader", plugin.getConfig().getString("chat.format", ""));
        } else {
            fmt = plugin.getConfig().getString("chat.format", "");
        }
        final Component prefix = Messages.color(plugin.placeholders().apply(p, fmt));
        e.renderer(ChatRenderer.viewerUnaware((source, name, message) -> prefix.append(message)));
    }
}
