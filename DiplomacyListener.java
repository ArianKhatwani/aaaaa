package ru.diamondsmp.clans.listener;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.ClanMember;

/** Дружественный огонь внутри клана и между союзниками (настраивается в config.yml). */
public final class DiplomacyListener implements Listener {
    private final DiamondClans plugin;

    public DiplomacyListener(DiamondClans plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player attacker = null;
        if (e.getDamager() instanceof Player p) attacker = p;
        else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player p) attacker = p;
        if (attacker == null || attacker.equals(victim)) return;
        ClanMember a = plugin.clans().getMember(attacker.getUniqueId());
        ClanMember v = plugin.clans().getMember(victim.getUniqueId());
        if (a == null || v == null) return;
        if (a.clanId == v.clanId) {
            if (!plugin.getConfig().getBoolean("diplomacy.friendly-fire-same-clan", false)) e.setCancelled(true);
        } else if (plugin.diplomacy().isAlly(a.clanId, v.clanId)) {
            if (!plugin.getConfig().getBoolean("diplomacy.friendly-fire-allies", false)) e.setCancelled(true);
        }
    }
}
