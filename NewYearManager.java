package ru.diamondsmp.clans.manager;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Новогодняя косметика: объёмные постройки из Display-сущностей (ёлка, снеговик, подарок)
 * и объёмные частицы вокруг игрока. Администратор открывает/закрывает косметику (/clanadmin newyear).
 * Сущности не сохраняются в мире (persistent=false) и создаются заново при загрузке чанка.
 */
public final class NewYearManager implements Listener {
    public static final List<String> TYPES = List.of("tree", "snowman", "gift");
    public static final String ADVENT = "advent";
    public static final List<String> EFFECTS = List.of("vortex", "garland", "snow");

    public record Struct(int id, int clanId, String type, String world, double x, double y, double z, double yaw) {}

    private static final Material[] PALETTE = {Material.RED_CONCRETE, Material.YELLOW_CONCRETE, Material.LIGHT_BLUE_CONCRETE,
            Material.WHITE_CONCRETE, Material.ORANGE_CONCRETE, Material.MAGENTA_CONCRETE};

    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();
    private final Map<Integer, Struct> structs = new ConcurrentHashMap<>();
    private final Map<Integer, List<UUID>> spawned = new HashMap<>();
    private final Map<Integer, List<UUID>> ornaments = new HashMap<>();
    private final Map<UUID, Integer> giftHitboxes = new HashMap<>();
    private final Map<Integer, List<UUID>> advDoors = new HashMap<>();
    private final Map<UUID, String> playerEffect = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastGift = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private boolean open;
    private int phase;
    private long step;

    public NewYearManager(DiamondClans plugin) { this.plugin = plugin; }

    // ---------- конфиг и состояние ----------
    private File stateFile() { return new File(plugin.getDataFolder(), "state.yml"); }

    public void load() {
        File f = new File(plugin.getDataFolder(), "newyear.yml");
        if (!f.exists()) plugin.saveResource("newyear.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        if (stateFile().exists()) open = YamlConfiguration.loadConfiguration(stateFile()).getBoolean("newyear.open", false);
        else open = cfg.getBoolean("settings.default-open", true);
    }

    private void saveState() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("newyear.open", open);
        try { y.save(stateFile()); } catch (Exception e) { plugin.getLogger().warning("Не удалось сохранить state.yml: " + e); }
    }

    public void init(List<ExtraRepository.NyStruct> rows, List<ExtraRepository.NyPlayer> players) {
        for (ExtraRepository.NyStruct r : rows) {
            boolean adv = r.type().equals(ADVENT) && r.clanId() == 0;
            if (!adv && (plugin.clans().getClan(r.clanId()) == null || !TYPES.contains(r.type()))) { plugin.extra().deleteNyStructure(r.id()); continue; }
            structs.put(r.id(), new Struct(r.id(), r.clanId(), r.type(), r.world(), r.x(), r.y(), r.z(), r.yaw()));
            nextId.accumulateAndGet(r.id() + 1, Math::max);
        }
        for (ExtraRepository.NyPlayer p : players) {
            try {
                UUID u = UUID.fromString(p.uuid());
                if (!p.effect().isEmpty()) playerEffect.put(u, p.effect());
                if (p.lastGift() > 0) lastGift.put(u, p.lastGift());
            } catch (IllegalArgumentException ignored) { }
        }
    }

    public boolean isOpen() { return open; }
    public int structureCount() { return structs.size(); }
    public int effectCount() { return playerEffect.size(); }
    public String structName(String type) { return cfg.getString("structures." + type + ".name", type); }
    public String effectName(String id) { return cfg.getString("effects." + id, id); }
    public long cost(String type) { return Math.max(0, cfg.getLong("structures." + type + ".cost", 0)); }
    public int maxPer(String type) { return cfg.getInt("structures." + type + ".max-per-clan", 1); }

    public int countOf(int clanId, String type) {
        int n = 0;
        for (Struct s : structs.values()) if (s.clanId() == clanId && s.type().equals(type)) n++;
        return n;
    }

    /** Открыть/закрыть косметику. При закрытии все постройки скрываются, при открытии — появляются снова. */
    public void setOpen(boolean value) {
        if (open == value) return;
        open = value;
        saveState();
        if (open) spawnAllLoaded(); else despawnAll();
        plugin.hats().refreshAll();
        Bukkit.broadcast(plugin.messages().component(open ? "ny-opened-broadcast" : "ny-closed-broadcast"));
    }

    // ---------- построение ----------
    private Location loc(Struct s) {
        World w = Bukkit.getWorld(s.world());
        return w == null ? null : new Location(w, s.x(), s.y(), s.z());
    }

    private static Vector3f rotated(Quaternionf q, double ox, double oz) {
        Vector3f v = new Vector3f((float) ox, 0f, (float) oz);
        q.transform(v);
        return v;
    }

    /** Куб из блока: ox/oz — смещение от центра постройки, oy — высота НИЗА куба, extra — доп. поворот (градусы). */
    private BlockDisplay block(Location base, double yawRad, Material m, double ox, double oy, double oz,
                               double sx, double sy, double sz, double extraDeg) {
        Quaternionf pos = new Quaternionf().rotateY((float) yawRad);
        Vector3f off = rotated(pos, ox, oz);
        Location l = new Location(base.getWorld(), base.getX() + off.x, base.getY() + oy, base.getZ() + off.z);
        Quaternionf rot = new Quaternionf().rotateY((float) (yawRad + Math.toRadians(extraDeg)));
        Vector3f center = new Vector3f((float) (sx / 2), 0f, (float) (sz / 2));
        rot.transform(center);
        return base.getWorld().spawn(l, BlockDisplay.class, d -> {
            d.setBlock(m.createBlockData());
            d.setTransformation(new Transformation(new Vector3f(-center.x, 0f, -center.z), rot,
                    new Vector3f((float) sx, (float) sy, (float) sz), new Quaternionf()));
            d.setBrightness(new Display.Brightness(15, 15));
            d.setPersistent(false);
        });
    }

    private ItemDisplay item(Location base, double yawRad, Material m, double ox, double oy, double oz, double scale,
                             double rollDeg, boolean glow) {
        Quaternionf pos = new Quaternionf().rotateY((float) yawRad);
        Vector3f off = rotated(pos, ox, oz);
        Location l = new Location(base.getWorld(), base.getX() + off.x, base.getY() + oy, base.getZ() + off.z);
        Quaternionf rot = new Quaternionf().rotateY((float) yawRad).rotateZ((float) Math.toRadians(rollDeg));
        return base.getWorld().spawn(l, ItemDisplay.class, d -> {
            d.setItemStack(new ItemStack(m));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setTransformation(new Transformation(new Vector3f(), rot, new Vector3f((float) scale, (float) scale, (float) scale), new Quaternionf()));
            d.setBrightness(new Display.Brightness(15, 15));
            d.setGlowing(glow);
            d.setPersistent(false);
        });
    }

    private TextDisplay text(Location base, double oy, Component c) {
        Location l = base.clone().add(0, oy, 0);
        return base.getWorld().spawn(l, TextDisplay.class, d -> {
            d.text(c);
            d.setBillboard(Display.Billboard.CENTER);
            d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            d.setShadowed(true);
            d.setPersistent(false);
        });
    }

    private Component label(Clan c) {
        return Messages.color(cfg.getString("label", "&6С Новым годом!").replace("{color}", c.color).replace("{tag}", c.tag));
    }

    private List<UUID> spawnTree(Struct s, Clan c) {
        List<UUID> ids = new ArrayList<>();
        List<UUID> orn = new ArrayList<>();
        Location b = loc(s);
        double th = -Math.toRadians(s.yaw());
        ids.add(block(b, th, Material.SPRUCE_LOG, 0, 0, 0, 0.7, 1.5, 0.7, 0).getUniqueId());
        double[][] tiers = {{3.8, 1.2}, {3.0, 2.1}, {2.2, 3.0}, {1.4, 3.9}};
        for (int i = 0; i < tiers.length; i++) {
            double w = tiers[i][0], y = tiers[i][1];
            ids.add(block(b, th, Material.GREEN_CONCRETE, 0, y, 0, w, 1.0, w, 0).getUniqueId());
            ids.add(block(b, th, Material.SNOW_BLOCK, 0, y + 1.0, 0, w * 0.75, 0.14, w * 0.75, 0).getUniqueId());
            for (int k = 0; k < 4; k++) {
                double a = i * 0.7 + k * Math.PI / 2;
                orn.add(block(b, th, PALETTE[(i + k) % PALETTE.length], Math.cos(a) * (w / 2), y + 0.4, Math.sin(a) * (w / 2), 0.3, 0.3, 0.3, 45).getUniqueId());
            }
        }
        ids.add(block(b, th, Material.GREEN_CONCRETE, 0, 4.9, 0, 0.7, 0.7, 0.7, 0).getUniqueId());
        ids.add(item(b, th, Material.NETHER_STAR, 0, 6.0, 0, 1.3, 0, true).getUniqueId());
        ids.add(block(b, th, Material.RED_CONCRETE, 2.4, 0, 0.8, 0.8, 0.8, 0.8, 20).getUniqueId());
        ids.add(block(b, th, Material.YELLOW_CONCRETE, 2.4, 0, 0.8, 0.85, 0.12, 0.2, 20).getUniqueId());
        ids.add(block(b, th, Material.LIGHT_BLUE_CONCRETE, -2.4, 0, -0.6, 0.6, 0.6, 0.6, -15).getUniqueId());
        ids.add(block(b, th, Material.MAGENTA_CONCRETE, -1.8, 0, 1.9, 0.7, 0.7, 0.7, 35).getUniqueId());
        ids.add(text(b, 7.0, label(c)).getUniqueId());
        ids.addAll(orn);
        ornaments.put(s.id(), orn);
        return ids;
    }

    private List<UUID> spawnSnowman(Struct s, Clan c) {
        List<UUID> ids = new ArrayList<>();
        Location b = loc(s);
        double th = -Math.toRadians(s.yaw());
        ids.add(block(b, th, Material.SNOW_BLOCK, 0, 0, 0, 1.1, 0.95, 1.1, 0).getUniqueId());
        ids.add(block(b, th, Material.SNOW_BLOCK, 0, 0.85, 0, 0.8, 0.8, 0.8, 0).getUniqueId());
        ids.add(block(b, th, Material.SNOW_BLOCK, 0, 1.55, 0, 0.6, 0.6, 0.6, 0).getUniqueId());
        ids.add(block(b, th, Material.RED_CONCRETE, 0, 1.45, 0, 0.66, 0.14, 0.66, 0).getUniqueId());
        ids.add(block(b, th, Material.RED_CONCRETE, 0.2, 1.1, 0.33, 0.14, 0.4, 0.1, 0).getUniqueId());
        for (int i = 0; i < 3; i++) ids.add(block(b, th, Material.BLACK_CONCRETE, 0, 0.95 + i * 0.22, 0.4, 0.1, 0.1, 0.06, 0).getUniqueId());
        ids.add(block(b, th, Material.BLACK_CONCRETE, -0.13, 1.95, 0.3, 0.09, 0.09, 0.06, 0).getUniqueId());
        ids.add(block(b, th, Material.BLACK_CONCRETE, 0.13, 1.95, 0.3, 0.09, 0.09, 0.06, 0).getUniqueId());
        ids.add(item(b, th, Material.CARROT, 0, 1.78, 0.45, 0.55, -90, false).getUniqueId());
        ids.add(block(b, th, Material.BLACK_CONCRETE, 0, 2.12, 0, 0.8, 0.08, 0.8, 0).getUniqueId());
        ids.add(block(b, th, Material.BLACK_CONCRETE, 0, 2.2, 0, 0.45, 0.42, 0.45, 0).getUniqueId());
        ids.add(item(b, th, Material.STICK, 0.62, 1.2, 0, 1.1, 40, false).getUniqueId());
        ids.add(item(b, th, Material.STICK, -0.62, 1.2, 0, 1.1, -40, false).getUniqueId());
        if (c != null) ids.add(text(b, 3.0, label(c)).getUniqueId());
        return ids;
    }

    private List<UUID> spawnGift(Struct s, Clan c) {
        List<UUID> ids = new ArrayList<>();
        Location b = loc(s);
        double th = -Math.toRadians(s.yaw());
        ids.add(block(b, th, Material.RED_CONCRETE, 0, 0, 0, 0.9, 0.8, 0.9, 0).getUniqueId());
        ids.add(block(b, th, Material.YELLOW_CONCRETE, 0, 0, 0, 0.2, 0.84, 0.94, 0).getUniqueId());
        ids.add(block(b, th, Material.YELLOW_CONCRETE, 0, 0, 0, 0.94, 0.84, 0.2, 0).getUniqueId());
        ids.add(block(b, th, Material.YELLOW_CONCRETE, -0.17, 0.8, 0, 0.3, 0.2, 0.2, 40).getUniqueId());
        ids.add(block(b, th, Material.YELLOW_CONCRETE, 0.17, 0.8, 0, 0.3, 0.2, 0.2, -40).getUniqueId());
        ids.add(text(b, 1.5, Messages.color("&6★ Подарок клана &8[" + c.color + c.tag + "&8]")).getUniqueId());
        Interaction hit = b.getWorld().spawn(b.clone().add(0, 0, 0), Interaction.class, i -> {
            i.setInteractionWidth(1.2f);
            i.setInteractionHeight(1.1f);
            i.setPersistent(false);
        });
        ids.add(hit.getUniqueId());
        giftHitboxes.put(hit.getUniqueId(), s.id());
        return ids;
    }

    private TextDisplay textAt(Location base, double th, double ox, double oy, double oz, Component c, double scale) {
        Vector3f off = rotated(new Quaternionf().rotateY((float) th), ox, oz);
        Location l = new Location(base.getWorld(), base.getX() + off.x, base.getY() + oy, base.getZ() + off.z);
        return base.getWorld().spawn(l, TextDisplay.class, d -> {
            d.text(c);
            d.setBillboard(Display.Billboard.VERTICAL);
            d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            d.setShadowed(true);
            d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f((float) scale, (float) scale, (float) scale), new Quaternionf()));
            d.setPersistent(false);
        });
    }

    private Material doorMaterial(int day) {
        return switch (plugin.advent().doorState(day)) {
            case 1 -> Material.YELLOW_CONCRETE;
            case 2 -> Material.LIME_CONCRETE;
            default -> Material.RED_CONCRETE;
        };
    }

    /** Адвент-снеговик: снеговик + объёмный календарь 5x5 дверок (цвет зависит от даты). */
    private List<UUID> spawnAdvent(Struct s) {
        List<UUID> ids = spawnSnowman(s, null);
        Location b = loc(s);
        double th = -Math.toRadians(s.yaw());
        ids.add(block(b, th, Material.SPRUCE_PLANKS, 0, 0.1, -1.62, 3.4, 2.9, 0.08, 0).getUniqueId());
        ids.add(block(b, th, Material.DARK_OAK_PLANKS, 0, 0.2, -1.56, 3.2, 2.7, 0.12, 0).getUniqueId());
        List<UUID> doors = new ArrayList<>();
        for (int r = 0; r < 5; r++) {
            for (int col = 0; col < 5; col++) {
                int day = r * 5 + col + 1;
                double x = (col - 2) * 0.6, y = 2.35 - r * 0.5;
                doors.add(block(b, th, doorMaterial(day), x, y, -1.47, 0.5, 0.38, 0.06, 0).getUniqueId());
                ids.add(textAt(b, th, x, y + 0.06, -1.41, Messages.color("&f&l" + day), 0.55).getUniqueId());
            }
        }
        ids.addAll(doors);
        advDoors.put(s.id(), doors);
        ids.add(textAt(b, th, 0, 3.35, 0, Messages.color("&b&lАдвент-снеговик\n&7ПКМ — календарь наград"), 1.0).getUniqueId());
        Interaction hit = b.getWorld().spawn(b.clone(), Interaction.class, i -> {
            i.setInteractionWidth(1.5f);
            i.setInteractionHeight(2.6f);
            i.setPersistent(false);
        });
        ids.add(hit.getUniqueId());
        giftHitboxes.put(hit.getUniqueId(), s.id());
        return ids;
    }

    /** Цвета дверок по дате; вызывается периодически. */
    public void refreshAdventDoors() {
        for (List<UUID> doors : advDoors.values()) {
            for (int i = 0; i < doors.size(); i++) {
                Entity e = Bukkit.getEntity(doors.get(i));
                if (e instanceof BlockDisplay bd) bd.setBlock(doorMaterial(i + 1).createBlockData());
            }
        }
    }

    // ---------- администрирование адвент-снеговиков ----------
    public Struct placeAdvent(Location l, double yaw) {
        Struct s = new Struct(nextId.getAndIncrement(), 0, ADVENT, l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), yaw);
        structs.put(s.id(), s);
        plugin.extra().saveNyStructure(new ExtraRepository.NyStruct(s.id(), 0, ADVENT, s.world(), s.x(), s.y(), s.z(), s.yaw()));
        spawn(s);
        return s;
    }

    public List<Struct> adventList() {
        List<Struct> out = new ArrayList<>();
        for (Struct s : structs.values()) if (s.type().equals(ADVENT)) out.add(s);
        out.sort(Comparator.comparingInt(Struct::id));
        return out;
    }

    public Struct adventById(int id) {
        Struct s = structs.get(id);
        return s != null && s.type().equals(ADVENT) ? s : null;
    }

    public Struct nearestAdvent(Location from, double maxDist) {
        Struct best = null;
        double bd = maxDist * maxDist;
        for (Struct s : adventList()) {
            if (!s.world().equals(from.getWorld().getName())) continue;
            double dx = s.x() - from.getX(), dy = s.y() - from.getY(), dz = s.z() - from.getZ();
            double d = dx * dx + dy * dy + dz * dz;
            if (d <= bd) { bd = d; best = s; }
        }
        return best;
    }

    public boolean removeAdvent(int id) {
        Struct s = adventById(id);
        if (s == null) return false;
        despawn(id);
        structs.remove(id);
        plugin.extra().deleteNyStructure(id);
        return true;
    }

    private void spawn(Struct s) {
        if (!open || spawned.containsKey(s.id())) return;
        Location l = loc(s);
        Clan c = s.clanId() == 0 ? null : plugin.clans().getClan(s.clanId());
        boolean adv = s.type().equals(ADVENT);
        if (l == null || (c == null && !adv) || !l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) return;
        List<UUID> ids = switch (s.type()) {
            case "tree" -> spawnTree(s, c);
            case "snowman" -> spawnSnowman(s, c);
            case ADVENT -> spawnAdvent(s);
            default -> spawnGift(s, c);
        };
        spawned.put(s.id(), ids);
    }

    private void despawn(int id) {
        List<UUID> ids = spawned.remove(id);
        ornaments.remove(id);
        advDoors.remove(id);
        if (ids == null) return;
        for (UUID u : ids) {
            giftHitboxes.remove(u);
            Entity e = Bukkit.getEntity(u);
            if (e != null) e.remove();
        }
    }

    public void spawnAllLoaded() { for (Struct s : structs.values()) spawn(s); }

    public void despawnAll() { for (Integer id : new ArrayList<>(spawned.keySet())) despawn(id); }

    // ---------- чанки ----------
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        if (!open || structs.isEmpty()) return;
        for (Struct s : structs.values()) {
            if (!s.world().equals(e.getWorld().getName())) continue;
            if (((int) Math.floor(s.x()) >> 4) == e.getChunk().getX() && ((int) Math.floor(s.z()) >> 4) == e.getChunk().getZ())
                Bukkit.getScheduler().runTask(plugin, () -> spawn(s));
        }
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        if (spawned.isEmpty()) return;
        for (Struct s : structs.values()) {
            if (!s.world().equals(e.getWorld().getName())) continue;
            if (((int) Math.floor(s.x()) >> 4) == e.getChunk().getX() && ((int) Math.floor(s.z()) >> 4) == e.getChunk().getZ()) despawn(s.id());
        }
    }

    // ---------- построить / убрать ----------
    public Result place(Player p, String type) {
        if (!open) return Result.fail("ny-closed");
        if (!TYPES.contains(type)) return Result.fail("ny-bad-type");
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_cosmetics")) return Result.fail("no-permission");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null) return Result.fail("not-in-clan");
        if (countOf(c.id, type) >= maxPer(type)) return Result.fail("ny-limit", "name", structName(type), "max", String.valueOf(maxPer(type)));
        Location pl = p.getLocation();
        if (!pl.clone().subtract(0, 0.2, 0).getBlock().getType().isSolid() && !pl.getBlock().getRelative(0, -1, 0).getType().isSolid())
            return Result.fail("ny-no-space");
        long cost = cost(type);
        if (c.balance < cost) return Result.fail("ny-funds", "cost", String.valueOf(cost), "balance", String.valueOf(c.balance));
        c.balance -= cost;
        plugin.clans().repo().saveClan(c);
        plugin.clans().repo().addTransaction(c.id, p.getUniqueId(), p.getName(), "NEWYEAR", cost, c.balance);
        double yaw = Math.round((pl.getYaw() + 180) / 45.0) * 45.0; // лицом к игроку
        Struct s = new Struct(nextId.getAndIncrement(), c.id, type, pl.getWorld().getName(), pl.getX(), Math.floor(pl.getY() + 0.01), pl.getZ(), yaw);
        structs.put(s.id(), s);
        plugin.extra().saveNyStructure(new ExtraRepository.NyStruct(s.id(), s.clanId(), s.type(), s.world(), s.x(), s.y(), s.z(), s.yaw()));
        plugin.clans().repo().addHistory(c.id, "NEWYEAR", "Новогодняя постройка: " + structName(type));
        spawn(s);
        plugin.messages().send(p, "ny-placed", "name", structName(type), "cost", String.valueOf(cost), "currency", plugin.bank().currency());
        return Result.ok();
    }

    public Result removeNearest(Player p) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_cosmetics")) return Result.fail("no-permission");
        Struct best = null;
        double bd = 100; // 10 блоков (квадрат)
        for (Struct s : structs.values()) {
            if (s.clanId() != me.clanId || !s.world().equals(p.getWorld().getName())) continue;
            double dx = s.x() - p.getLocation().getX(), dz = s.z() - p.getLocation().getZ();
            double d = dx * dx + dz * dz;
            if (d <= bd) { bd = d; best = s; }
        }
        if (best == null) return Result.fail("ny-none-near");
        despawn(best.id());
        structs.remove(best.id());
        plugin.extra().deleteNyStructure(best.id());
        plugin.messages().send(p, "ny-removed", "name", structName(best.type()));
        return Result.ok();
    }

    /** Удаляет все постройки клана (роспуск) или все вообще (clanId < 0). */
    public int clear(int clanId) {
        int n = 0;
        for (Struct s : new ArrayList<>(structs.values())) {
            if (clanId >= 0 && s.clanId() != clanId) continue;
            despawn(s.id());
            structs.remove(s.id());
            plugin.extra().deleteNyStructure(s.id());
            n++;
        }
        return n;
    }

    public void onClanDisband(Clan c) { clear(c.id); }

    // ---------- подарок ----------
    @EventHandler
    public void onInteract(PlayerInteractEntityEvent e) {
        Integer sid = giftHitboxes.get(e.getRightClicked().getUniqueId());
        if (sid == null) return;
        e.setCancelled(true);
        if (e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        Struct s = structs.get(sid);
        if (s == null) return;
        if (!open) { plugin.messages().send(p, "ny-closed"); return; }
        if (s.type().equals(ADVENT)) { plugin.gui().extra().openAdvent(p); return; }
        ClanMember m = plugin.clans().getMember(p.getUniqueId());
        if (m == null || m.clanId != s.clanId()) { plugin.messages().send(p, "ny-gift-foreign"); return; }
        long now = System.currentTimeMillis();
        long cd = cfg.getLong("gift.cooldown-hours", 24) * 3_600_000L;
        long last = lastGift.getOrDefault(p.getUniqueId(), 0L);
        if (now - last < cd) {
            plugin.messages().send(p, "ny-gift-wait", "hours", String.valueOf((cd - (now - last)) / 3_600_000L + 1));
            return;
        }
        long reward = Math.max(0, cfg.getLong("gift.reward", 0));
        if (reward > 0 && !plugin.economy().deposit(p.getUniqueId(), reward)) return;
        lastGift.put(p.getUniqueId(), now);
        plugin.extra().saveNyPlayer(p.getUniqueId().toString(), playerEffect.getOrDefault(p.getUniqueId(), ""), now);
        p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1.2, 0), 30, 0.5, 0.6, 0.5, 0.2);
        plugin.messages().send(p, "ny-gift-got", "amount", String.valueOf(reward), "currency", plugin.bank().currency());
    }

    // ---------- эффекты вокруг игрока ----------
    public Result setEffect(Player p, String id) {
        if (!open) return Result.fail("ny-closed");
        if (id.equals("off")) {
            playerEffect.remove(p.getUniqueId());
            plugin.extra().saveNyPlayer(p.getUniqueId().toString(), "", lastGift.getOrDefault(p.getUniqueId(), 0L));
            plugin.messages().send(p, "ny-effect-off");
            return Result.ok();
        }
        if (!EFFECTS.contains(id)) return Result.fail("ny-effect-unknown");
        playerEffect.put(p.getUniqueId(), id);
        plugin.extra().saveNyPlayer(p.getUniqueId().toString(), id, lastGift.getOrDefault(p.getUniqueId(), 0L));
        plugin.messages().send(p, "ny-effect-set", "name", effectName(id));
        return Result.ok();
    }

    public String effectOf(UUID u) { return playerEffect.getOrDefault(u, ""); }

    /** Каждые 2 тика: объёмные частицы. */
    public void effectsTick() {
        if (!open || playerEffect.isEmpty()) return;
        step++;
        double t = step * 0.35;
        for (Map.Entry<UUID, String> en : playerEffect.entrySet()) {
            Player p = Bukkit.getPlayer(en.getKey());
            if (p == null || p.isDead() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
            Location base = p.getLocation();
            World w = base.getWorld();
            switch (en.getValue()) {
                case "vortex" -> {
                    // спираль из 3 нитей, поднимающаяся вокруг игрока
                    for (int i = 0; i < 3; i++) {
                        double a = t + i * (Math.PI * 2 / 3);
                        double h = ((t * 0.18 + i * 0.66) % 2.1);
                        w.spawnParticle(Particle.SNOWFLAKE, base.getX() + Math.cos(a) * 0.9, base.getY() + h, base.getZ() + Math.sin(a) * 0.9, 1, 0, 0, 0, 0);
                    }
                }
                case "garland" -> {
                    // кольцо из цветных огоньков на уровне пояса (красный/золотой/зелёный)
                    Color[] cs = {Color.RED, Color.fromRGB(255, 200, 0), Color.LIME};
                    for (int i = 0; i < 6; i++) {
                        double a = t * 0.6 + i * (Math.PI / 3);
                        w.spawnParticle(Particle.DUST, base.getX() + Math.cos(a) * 0.8, base.getY() + 1.0 + Math.sin(a * 2) * 0.15, base.getZ() + Math.sin(a) * 0.8,
                                1, 0, 0, 0, 0, new Particle.DustOptions(cs[i % cs.length], 1.1f));
                    }
                }
                default -> {
                    // снегопад над головой
                    Random r = new Random(step * 31 + en.getKey().hashCode());
                    for (int i = 0; i < 4; i++) {
                        double a = r.nextDouble() * Math.PI * 2, d = Math.sqrt(r.nextDouble()) * 1.3;
                        w.spawnParticle(Particle.SNOWFLAKE, base.getX() + Math.cos(a) * d, base.getY() + 2.4 + r.nextDouble() * 0.4,
                                base.getZ() + Math.sin(a) * d, 0, 0, -0.35, 0, 0.5);
                    }
                }
            }
        }
    }

    /** Раз в секунду: мерцание шаров на ёлках. */
    public void twinkleTick() {
        if (open && !advDoors.isEmpty() && phase % 30 == 0) refreshAdventDoors();
        if (!open || ornaments.isEmpty()) { phase++; return; }
        phase++;
        for (List<UUID> list : ornaments.values()) {
            for (int i = 0; i < list.size(); i++) {
                Entity e = Bukkit.getEntity(list.get(i));
                if (e instanceof BlockDisplay bd) bd.setBlock(PALETTE[(i + phase) % PALETTE.length].createBlockData());
            }
        }
    }

    public void shutdown() { despawnAll(); }
}
