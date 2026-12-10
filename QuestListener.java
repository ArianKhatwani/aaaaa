package ru.diamondsmp.clans.listener;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Registry;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;

import java.util.HashSet;
import java.util.Set;

/** События, двигающие прогресс клановых заданий. */
public final class QuestListener implements Listener {
    private final DiamondClans plugin;
    private final Set<String> placed = new HashSet<>();

    public QuestListener(DiamondClans plugin) { this.plugin = plugin; }

    private static String key(org.bukkit.block.Block b) {
        return b.getWorld().getUID() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (!plugin.quests().isTracked(e.getBlockPlaced().getType())) return;
        if (placed.size() > 50_000) placed.clear();
        placed.add(key(e.getBlockPlaced())); // защита от «поставил-сломал»
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.CREATIVE) return;
        if (!plugin.quests().isTracked(e.getBlock().getType())) return;
        if (placed.remove(key(e.getBlock()))) return;
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        if (c != null) plugin.quests().progress(c, "MINE", e.getBlock().getType().name(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMobDeath(EntityDeathEvent e) {
        if (e.getEntity() instanceof Player) return;
        Player k = e.getEntity().getKiller();
        if (k == null) return;
        Clan c = plugin.clans().getClanOf(k.getUniqueId());
        if (c != null) plugin.quests().progress(c, "KILL_MOB", e.getEntityType().name(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSmelt(FurnaceExtractEvent e) {
        Clan c = plugin.clans().getClanOf(e.getPlayer().getUniqueId());
        if (c != null && e.getItemAmount() > 0) plugin.quests().progress(c, "SMELT", e.getItemType().name(), e.getItemAmount());
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location f = e.getFrom(), t = e.getTo();
        if (t == null || ((f.getBlockX() >> 4) == (t.getBlockX() >> 4) && (f.getBlockZ() >> 4) == (t.getBlockZ() >> 4))) return;
        Clan c = plugin.clans().getClanOf(e.getPlayer().getUniqueId());
        if (c == null) return;
        Biome b = t.getWorld().getBiome(t);
        var k = Registry.BIOME.getKey(b);
        plugin.quests().progressBiome(c, k != null ? k.toString() : b.toString());
    }
}
