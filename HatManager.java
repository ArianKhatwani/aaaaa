package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Объёмные головные уборы из Display-сущностей. Детали — кубы-блоки, которые двигаются за головой игрока
 * (двигаются только когда игрок сдвинулся; анимированные детали — нимб, пропеллер — обновляются постоянно).
 * От владельца детали скрыты (hideEntity), чтобы не закрывали обзор.
 */
public final class HatManager implements Listener {
    /** Деталь: смещение от центра головы (ox, oz) и высота НИЗА куба над макушкой (oy). orbitR > 0 — вращение вокруг оси. */
    public record Part(Material mat, double ox, double oy, double oz, double sx, double sy, double sz,
                       double orbitR, double orbitSpeed, double orbitPhase) {}

    public record Hat(String id, String name, Material icon, boolean seasonal, String how, List<Part> parts) {
        public boolean animated() { return parts.stream().anyMatch(p -> p.orbitR() > 0); }
    }

    private static final class Wear {
        final String hat;
        final List<BlockDisplay> displays = new ArrayList<>();
        final List<Part> parts;
        final boolean animated;
        boolean hidden;
        double lx = Double.NaN, ly, lz;

        Wear(String hat, List<Part> parts, boolean animated) { this.hat = hat; this.parts = parts; this.animated = animated; }
    }

    private final DiamondClans plugin;
    private final Map<String, Hat> hats = new LinkedHashMap<>();
    private final Map<UUID, Set<String>> owned = new ConcurrentHashMap<>();
    private final Map<UUID, String> saved = new ConcurrentHashMap<>();
    private final Map<UUID, Wear> wearing = new HashMap<>();
    private double yOffset = 0.02;
    private long step;

    public HatManager(DiamondClans plugin) { this.plugin = plugin; }

    // ---------- каталог (геометрия в коде) ----------
    private static Part b(Material m, double ox, double oy, double oz, double sx, double sy, double sz) {
        return new Part(m, ox, oy, oz, sx, sy, sz, 0, 0, 0);
    }

    private static Part orb(Material m, double oy, double size, double r, double speed, double phase) {
        return new Part(m, 0, oy, 0, size, size, size, r, speed, phase);
    }

    private static Map<String, List<Part>> geometry() {
        Map<String, List<Part>> g = new LinkedHashMap<>();
        g.put("santa", List.of(
                b(Material.WHITE_WOOL, 0, 0, 0, .62, .10, .62), b(Material.RED_WOOL, 0, .10, 0, .50, .14, .50),
                b(Material.RED_WOOL, .03, .24, 0, .40, .14, .40), b(Material.RED_WOOL, .08, .38, 0, .30, .14, .30),
                b(Material.RED_WOOL, .14, .52, 0, .20, .14, .20), b(Material.WHITE_WOOL, .20, .60, 0, .15, .15, .15)));
        g.put("elf", List.of(
                b(Material.RED_CONCRETE, 0, 0, 0, .56, .08, .56), b(Material.GREEN_CONCRETE, 0, .08, 0, .50, .14, .50),
                b(Material.GREEN_CONCRETE, 0, .22, 0, .40, .14, .40), b(Material.GREEN_CONCRETE, 0, .36, 0, .30, .14, .30),
                b(Material.GREEN_CONCRETE, 0, .50, 0, .20, .14, .20), b(Material.GREEN_CONCRETE, 0, .64, 0, .12, .14, .12),
                b(Material.GOLD_BLOCK, 0, .78, 0, .10, .10, .10)));
        List<Part> crown = new ArrayList<>(List.of(b(Material.GOLD_BLOCK, 0, 0, 0, .56, .12, .56)));
        for (double sx : new double[]{-.22, .22}) for (double sz : new double[]{-.22, .22}) crown.add(b(Material.GOLD_BLOCK, sx, .12, sz, .10, .20, .10));
        crown.add(b(Material.GOLD_BLOCK, 0, .12, .24, .08, .14, .08));
        crown.add(b(Material.GOLD_BLOCK, 0, .12, -.24, .08, .14, .08));
        crown.add(b(Material.GOLD_BLOCK, .24, .12, 0, .08, .14, .08));
        crown.add(b(Material.GOLD_BLOCK, -.24, .12, 0, .08, .14, .08));
        crown.add(b(Material.RED_CONCRETE, 0, .02, .285, .12, .08, .03));
        crown.add(b(Material.RED_CONCRETE, 0, .02, -.285, .12, .08, .03));
        crown.add(b(Material.LIGHT_BLUE_CONCRETE, .285, .02, 0, .03, .08, .12));
        crown.add(b(Material.LIGHT_BLUE_CONCRETE, -.285, .02, 0, .03, .08, .12));
        g.put("crown", crown);
        g.put("topper", List.of(
                b(Material.BLACK_CONCRETE, 0, 0, 0, .72, .06, .72), b(Material.BLACK_CONCRETE, 0, .06, 0, .46, .42, .46),
                b(Material.RED_CONCRETE, 0, .08, 0, .48, .08, .48)));
        g.put("wizard", List.of(
                b(Material.PURPLE_CONCRETE, 0, 0, 0, .90, .06, .90), b(Material.PURPLE_CONCRETE, 0, .06, 0, .50, .16, .50),
                b(Material.PURPLE_CONCRETE, .02, .22, 0, .40, .16, .40), b(Material.PURPLE_CONCRETE, .05, .38, 0, .30, .16, .30),
                b(Material.PURPLE_CONCRETE, .10, .54, 0, .20, .16, .20), b(Material.PURPLE_CONCRETE, .16, .70, 0, .12, .14, .12),
                b(Material.YELLOW_CONCRETE, .26, .10, .05, .07, .07, .07), b(Material.YELLOW_CONCRETE, -.20, .30, .12, .07, .07, .07),
                b(Material.YELLOW_CONCRETE, .05, .45, -.14, .07, .07, .07)));
        List<Part> halo = new ArrayList<>();
        for (int i = 0; i < 8; i++) halo.add(orb(Material.GLOWSTONE, .55, .09, .34, .08, i * Math.PI / 4));
        g.put("halo", halo);
        g.put("propeller", List.of(
                b(Material.RED_CONCRETE, 0, 0, 0, .52, .12, .52), b(Material.YELLOW_CONCRETE, 0, .12, 0, .10, .10, .10),
                b(Material.WHITE_CONCRETE, 0, .22, 0, .04, .10, .04),
                orb(Material.BLUE_CONCRETE, .32, .08, .13, .7, 0), orb(Material.BLUE_CONCRETE, .32, .08, .13, .7, Math.PI),
                orb(Material.LIGHT_BLUE_CONCRETE, .32, .08, .26, .7, 0), orb(Material.LIGHT_BLUE_CONCRETE, .32, .08, .26, .7, Math.PI)));
        g.put("minitree", List.of(
                b(Material.SPRUCE_LOG, 0, 0, 0, .12, .10, .12), b(Material.GREEN_CONCRETE, 0, .10, 0, .50, .12, .50),
                b(Material.GREEN_CONCRETE, 0, .22, 0, .40, .12, .40), b(Material.GREEN_CONCRETE, 0, .34, 0, .30, .12, .30),
                b(Material.GREEN_CONCRETE, 0, .46, 0, .20, .12, .20), b(Material.YELLOW_CONCRETE, 0, .58, 0, .10, .10, .10),
                b(Material.RED_CONCRETE, .22, .14, 0, .06, .06, .06), b(Material.LIGHT_BLUE_CONCRETE, -.15, .26, .1, .06, .06, .06),
                b(Material.MAGENTA_CONCRETE, .05, .38, -.12, .06, .06, .06)));
        List<Part> dc = new ArrayList<>(List.of(b(Material.DIAMOND_BLOCK, 0, 0, 0, .56, .12, .56)));
        for (double sx : new double[]{-.22, .22}) for (double sz : new double[]{-.22, .22}) dc.add(b(Material.DIAMOND_BLOCK, sx, .12, sz, .10, .22, .10));
        dc.add(b(Material.DIAMOND_BLOCK, 0, .12, .24, .08, .16, .08));
        dc.add(b(Material.DIAMOND_BLOCK, 0, .12, -.24, .08, .16, .08));
        dc.add(b(Material.LIGHT_BLUE_CONCRETE, 0, .02, .285, .14, .08, .03));
        dc.add(b(Material.LIGHT_BLUE_CONCRETE, 0, .02, -.285, .14, .08, .03));
        for (int i = 0; i < 4; i++) dc.add(orb(Material.LIGHT_BLUE_STAINED_GLASS, .38, .07, .42, .12, i * Math.PI / 2));
        g.put("diamond_crown", dc);
        return g;
    }

    public void load() {
        File f = new File(plugin.getDataFolder(), "hats.yml");
        if (!f.exists()) plugin.saveResource("hats.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        yOffset = y.getDouble("settings.y-offset", 0.02);
        hats.clear();
        ConfigurationSection hs = y.getConfigurationSection("hats");
        for (Map.Entry<String, List<Part>> en : geometry().entrySet()) {
            String id = en.getKey();
            ConfigurationSection c = hs == null ? null : hs.getConfigurationSection(id);
            Material icon = c == null ? null : Material.matchMaterial(c.getString("icon", "LEATHER_HELMET"));
            hats.put(id, new Hat(id, c == null ? id : c.getString("name", id), icon != null ? icon : Material.LEATHER_HELMET,
                    c == null || c.getBoolean("seasonal", true), c == null ? "—" : c.getString("how", "—"), en.getValue()));
        }
    }

    public void init(Map<String, Set<String>> ownedRows, Map<String, String> equippedRows) {
        for (Map.Entry<String, Set<String>> e : ownedRows.entrySet()) {
            try { owned.put(UUID.fromString(e.getKey()), ConcurrentHashMap.newKeySet()); owned.get(UUID.fromString(e.getKey())).addAll(e.getValue()); }
            catch (IllegalArgumentException ignored) { }
        }
        for (Map.Entry<String, String> e : equippedRows.entrySet()) {
            try { saved.put(UUID.fromString(e.getKey()), e.getValue()); } catch (IllegalArgumentException ignored) { }
        }
    }

    // ---------- данные ----------
    public Collection<Hat> all() { return hats.values(); }
    public Hat get(String id) { return id == null ? null : hats.get(id.toLowerCase()); }
    public boolean owns(UUID u, String id) { Set<String> s = owned.get(u); return s != null && s.contains(id); }
    public Set<String> ownedOf(UUID u) { return owned.getOrDefault(u, Set.of()); }
    public String equippedOf(UUID u) { return wearing.containsKey(u) ? wearing.get(u).hat : ""; }
    public String savedOf(UUID u) { return saved.getOrDefault(u, ""); }
    public boolean available(Hat h) { return !h.seasonal() || plugin.newYear().isOpen(); }

    /** Выдать убор. @return true, если убор у игрока появился впервые. */
    public boolean give(UUID u, String id) {
        if (!hats.containsKey(id)) return false;
        boolean added = owned.computeIfAbsent(u, k -> ConcurrentHashMap.newKeySet()).add(id);
        if (added) plugin.extra().saveHat(u.toString(), id);
        return added;
    }

    public boolean take(UUID u, String id) {
        Set<String> s = owned.get(u);
        if (s == null || !s.remove(id)) return false;
        plugin.extra().deleteHat(u.toString(), id);
        Player p = Bukkit.getPlayer(u);
        if (p != null && id.equals(equippedOf(u))) unequip(p, true);
        else if (id.equals(saved.get(u))) { saved.remove(u); plugin.extra().deleteEquipped(u.toString()); }
        return true;
    }

    // ---------- надеть / снять ----------
    public Result equip(Player p, String id) {
        Hat h = get(id);
        if (h == null) return Result.fail("hat-unknown", "list", String.join(", ", hats.keySet()));
        if (!owns(p.getUniqueId(), h.id())) return Result.fail("hat-not-owned", "how", h.how());
        if (!available(h)) return Result.fail("ny-closed");
        spawnHat(p, h);
        saved.put(p.getUniqueId(), h.id());
        plugin.extra().saveEquipped(p.getUniqueId().toString(), h.id());
        plugin.messages().send(p, "hat-equipped", "name", h.name());
        return Result.ok();
    }

    public void unequip(Player p, boolean persist) {
        removeWear(wearing.remove(p.getUniqueId()));
        if (persist) {
            saved.remove(p.getUniqueId());
            plugin.extra().deleteEquipped(p.getUniqueId().toString());
        }
    }

    private void removeWear(Wear w) {
        if (w == null) return;
        for (BlockDisplay d : w.displays) if (d != null && d.isValid()) d.remove();
        w.displays.clear();
    }

    private void spawnHat(Player p, Hat h) {
        removeWear(wearing.remove(p.getUniqueId()));
        Wear w = new Wear(h.id(), h.parts(), h.animated());
        Location base = p.getEyeLocation();
        World world = base.getWorld();
        for (Part pt : h.parts()) {
            Location l = new Location(world, base.getX() + pt.ox(), base.getY() + 0.18 + pt.oy(), base.getZ() + pt.oz());
            BlockDisplay d = world.spawn(l, BlockDisplay.class, bd -> {
                bd.setBlock(pt.mat().createBlockData());
                bd.setTransformation(new Transformation(new Vector3f((float) (-pt.sx() / 2), 0f, (float) (-pt.sz() / 2)), new Quaternionf(),
                        new Vector3f((float) pt.sx(), (float) pt.sy(), (float) pt.sz()), new Quaternionf()));
                bd.setBrightness(new Display.Brightness(15, 15));
                bd.setTeleportDuration(2);
                bd.setPersistent(false);
            });
            p.hideEntity(plugin, d);
            w.displays.add(d);
        }
        wearing.put(p.getUniqueId(), w);
    }

    // ---------- цикл (раз в 2 тика) ----------
    public void tick() {
        if (wearing.isEmpty()) return;
        step++;
        for (Iterator<Map.Entry<UUID, Wear>> it = wearing.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Wear> en = it.next();
            Wear w = en.getValue();
            Player p = Bukkit.getPlayer(en.getKey());
            Hat hat = hats.get(w.hat);
            if (p == null || !p.isOnline() || hat == null || !available(hat)) {
                removeWear(w);
                it.remove();
                continue;
            }
            boolean hide = p.isDead() || p.getGameMode() == GameMode.SPECTATOR || p.isInvisible()
                    || p.isSwimming() || p.isGliding() || p.isSleeping() || p.isRiptiding();
            if (hide != w.hidden) {
                w.hidden = hide;
                for (BlockDisplay d : w.displays) d.setViewRange(hide ? 0f : 1f);
            }
            if (hide) continue;
            Location eye = p.getEyeLocation();
            double y = eye.getY() + 0.18 + yOffset;
            boolean moved = Double.isNaN(w.lx) || Math.abs(w.lx - eye.getX()) > 0.005 || Math.abs(w.ly - y) > 0.005 || Math.abs(w.lz - eye.getZ()) > 0.005;
            if (!moved && !w.animated) continue;
            w.lx = eye.getX();
            w.ly = y;
            w.lz = eye.getZ();
            for (int i = 0; i < w.parts.size() && i < w.displays.size(); i++) {
                Part pt = w.parts.get(i);
                BlockDisplay d = w.displays.get(i);
                if (!d.isValid()) continue;
                double x = eye.getX() + pt.ox(), z = eye.getZ() + pt.oz();
                if (pt.orbitR() > 0) {
                    double a = pt.orbitPhase() + step * pt.orbitSpeed();
                    x += Math.cos(a) * pt.orbitR();
                    z += Math.sin(a) * pt.orbitR();
                }
                d.teleport(new Location(eye.getWorld(), x, y + pt.oy(), z));
            }
        }
    }

    /** Вызывается при открытии/закрытии новогодней косметики: надеть сохранённые убры или скрыть сезонные. */
    public void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) restore(p);
    }

    private void restore(Player p) {
        String id = saved.get(p.getUniqueId());
        if (id == null || wearing.containsKey(p.getUniqueId())) return;
        Hat h = hats.get(id);
        if (h != null && owns(p.getUniqueId(), id) && available(h)) spawnHat(p, h);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) restore(p); }, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        removeWear(wearing.remove(e.getPlayer().getUniqueId()));
    }

    public void shutdown() {
        for (Wear w : wearing.values()) removeWear(w);
        wearing.clear();
    }
}
