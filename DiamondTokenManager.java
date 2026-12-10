package ru.diamondsmp.clans.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Алмазный токен — редчайший трофей (по умолчанию 1 к 137 500 за убийство моба).
 * Крутая анимация: парящий вращающийся алмаз, двойная спираль, световой столб, ударные кольца, салют.
 * Мобы со спавнеров/яиц/ферм-разведения токен не дают. Админ может выдавать токены и спавнить мобов с гарантированным токеном.
 */
public final class DiamondTokenManager implements Listener {
    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();
    private final NamespacedKey tokenKey;
    private final NamespacedKey noTokenKey;
    private final NamespacedKey guaranteeKey;
    private final Set<CreatureSpawnEvent.SpawnReason> excluded = EnumSet.noneOf(CreatureSpawnEvent.SpawnReason.class);
    private final Map<UUID, int[]> daily = new HashMap<>(); // [epochDay, count]
    private final Set<Entity> animationEntities = Collections.newSetFromMap(new IdentityHashMap<>());

    public DiamondTokenManager(DiamondClans plugin) {
        this.plugin = plugin;
        this.tokenKey = new NamespacedKey(plugin, "diamond_token");
        this.noTokenKey = new NamespacedKey(plugin, "no_token");
        this.guaranteeKey = new NamespacedKey(plugin, "token_guarantee");
    }

    public void load() {
        File f = new File(plugin.getDataFolder(), "tokens.yml");
        if (!f.exists()) plugin.saveResource("tokens.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        excluded.clear();
        for (String s : cfg.getStringList("exclude-spawn-reasons")) {
            try { excluded.add(CreatureSpawnEvent.SpawnReason.valueOf(s.toUpperCase())); }
            catch (IllegalArgumentException e) { plugin.getLogger().warning("tokens.yml: неизвестная причина спавна " + s); }
        }
    }

    public long denominator() { return Math.max(1, cfg.getLong("chance-denominator", 137_500)); }

    private String fmt(long n) { return String.format("%,d", n).replace(',', ' ').replace('\u00a0', ' '); }

    // ---------- предмет ----------
    public ItemStack createToken(int amount) {
        ItemStack it = new ItemStack(Material.DIAMOND, Math.max(1, Math.min(64, amount)));
        ItemMeta m = it.getItemMeta();
        m.displayName(Messages.color("&b&l✦ Алмазный токен ✦").decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        m.lore(List.of(
                Messages.color("&7Редчайший трофей сервера.").decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false),
                Messages.color("&7Шанс выпадения: &b1 к " + fmt(denominator())).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false),
                Messages.color(" ").decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false),
                Messages.color("&eПКМ — обменять на награды").decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
        m.setEnchantmentGlintOverride(true);
        m.getPersistentDataContainer().set(tokenKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    public boolean isToken(ItemStack it) {
        if (it == null || it.getType() != Material.DIAMOND || !it.hasItemMeta()) return false;
        return it.getItemMeta().getPersistentDataContainer().has(tokenKey, PersistentDataType.BYTE);
    }

    private void giveItem(Player p, ItemStack it) {
        for (ItemStack rest : p.getInventory().addItem(it).values()) {
            org.bukkit.entity.Item dropped = p.getWorld().dropItem(p.getLocation(), rest);
            dropped.setInvulnerable(true);
            dropped.setOwner(p.getUniqueId());
        }
    }

    // ---------- выпадение ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (excluded.contains(e.getSpawnReason()))
            e.getEntity().getPersistentDataContainer().set(noTokenKey, PersistentDataType.BYTE, (byte) 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof Mob mob)) return;
        Player killer = mob.getKiller();
        if (killer == null) return;
        var pdc = mob.getPersistentDataContainer();
        boolean guaranteed = pdc.has(guaranteeKey, PersistentDataType.BYTE);
        if (!guaranteed) {
            if (!cfg.getBoolean("enabled", true) || pdc.has(noTokenKey, PersistentDataType.BYTE)) return;
            if (ThreadLocalRandom.current().nextLong(denominator()) != 0L) return;
            int max = cfg.getInt("max-per-player-per-day", 1);
            if (max > 0) {
                long day = LocalDate.now().toEpochDay();
                int[] st = daily.computeIfAbsent(killer.getUniqueId(), k -> new int[]{day, 0});
                if (st[0] != day) { st[0] = (int) day; st[1] = 0; }
                if (st[1] >= max) return;
                st[1]++;
            }
        }
        award(killer, mob.getLocation(), guaranteed ? "гарантированный моб" : "убийство моба " + mob.getType().name());
    }

    /** Выдать токен с анимацией. */
    public void award(Player p, Location at, String source) {
        giveItem(p, createToken(1));
        plugin.extra().addTokenLog(p.getUniqueId().toString(), p.getName(), source);
        String chance = fmt(denominator());
        p.showTitle(Title.title(plugin.messages().component("token-title"), plugin.messages().component("token-subtitle", "chance", chance),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofSeconds(1))));
        if (cfg.getBoolean("broadcast", true))
            Bukkit.broadcast(plugin.messages().component("token-broadcast", "player", p.getName(), "chance", chance));
        animate(at.clone(), p);
    }

    // ---------- анимация ----------
    private static void sound(Location l, String key, float vol, float pitch) { l.getWorld().playSound(l, key, vol, pitch); }

    private void ring(Location c, double radius, int points, Particle particle) {
        for (int i = 0; i < points; i++) {
            double a = i * Math.PI * 2 / points;
            c.getWorld().spawnParticle(particle, c.getX() + Math.cos(a) * radius, c.getY(), c.getZ() + Math.sin(a) * radius, 1, 0, 0, 0, 0);
        }
    }

    public void animate(Location base, Player observer) {
        World w = base.getWorld();
        final int total = Math.max(40, cfg.getInt("animation.duration-ticks", 140)) / 2;
        final int fireworks = Math.max(0, cfg.getInt("animation.fireworks", 6));
        final int beam = Math.max(5, cfg.getInt("animation.beam-height", 30));
        final Location origin = base.clone();
        ItemDisplay gem = w.spawn(origin.clone().add(0, 1.0, 0), ItemDisplay.class, d -> {
            d.setItemStack(new ItemStack(Material.DIAMOND));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setGlowing(true);
            d.setGlowColorOverride(Color.AQUA);
            d.setPersistent(false);
            d.setTeleportDuration(2);
        });
        TextDisplay label = w.spawn(origin.clone().add(0, 2.4, 0), TextDisplay.class, d -> {
            d.text(Messages.color("&b&l✦ АЛМАЗНЫЙ ТОКЕН ✦\n&f" + (observer == null ? "" : observer.getName())));
            d.setBillboard(Display.Billboard.CENTER);
            d.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            d.setShadowed(true);
            d.setPersistent(false);
            d.setTeleportDuration(2);
        });
        animationEntities.add(gem);
        animationEntities.add(label);
        sound(origin, "ui.toast.challenge_complete", 1.5f, 1.0f);
        sound(origin, "block.beacon.activate", 1.2f, 1.2f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!gem.isValid() || t >= total) {
                    finish();
                    return;
                }
                double f = t / (double) total;
                double y = 1.0 + f * 4.5;
                Location gp = origin.clone().add(0, y, 0);
                gem.teleport(gp);
                label.teleport(gp.clone().add(0, 1.4, 0));
                float scale = (float) (1.5 + 0.35 * Math.sin(t * 0.5));
                gem.setTransformation(new Transformation(new Vector3f(), new Quaternionf().rotateY((float) (t * 0.55)),
                        new Vector3f(scale, scale, scale), new Quaternionf()));
                gem.setInterpolationDelay(0);
                gem.setInterpolationDuration(2);

                // двойная спираль вокруг алмаза
                double r = 1.3 * (1 - f * 0.45);
                for (int k = 0; k < 2; k++) {
                    double a = t * 0.55 + k * Math.PI;
                    double hy = origin.getY() + 0.2 + f * 5.2;
                    w.spawnParticle(Particle.DUST, origin.getX() + Math.cos(a) * r, hy, origin.getZ() + Math.sin(a) * r, 2, 0.04, 0.04, 0.04, 0,
                            new Particle.DustOptions(Color.AQUA, 1.4f));
                    w.spawnParticle(Particle.END_ROD, origin.getX() + Math.cos(a + 0.4) * r, hy + 0.15, origin.getZ() + Math.sin(a + 0.4) * r, 1, 0, 0, 0, 0.01);
                }
                // световой столб
                if (t % 2 == 0) {
                    for (int h = 0; h < beam; h += 2) w.spawnParticle(Particle.END_ROD, origin.getX(), origin.getY() + h, origin.getZ(), 1, 0.05, 0, 0.05, 0);
                }
                // ударные кольца
                if (t % 10 == 0) {
                    for (int i = 0; i < 6; i++) {
                        final double rad = 0.6 + i * 0.7;
                        Bukkit.getScheduler().runTaskLater(plugin, () -> ring(origin.clone().add(0, 0.2, 0), rad, 28, Particle.END_ROD), i * 2L);
                    }
                }
                // звуки
                if (t == 10) sound(origin, "entity.player.levelup", 1.4f, 0.8f);
                if (t == 30) sound(origin, "entity.player.levelup", 1.4f, 1.3f);
                if (t == 45) sound(origin, "entity.firework_rocket.launch", 1.5f, 1.0f);
                // салют высоко над местом (вне радиуса урона)
                if (fireworks > 0 && t >= total - 18 && t % Math.max(1, 14 / fireworks) == 0) {
                    ThreadLocalRandom rnd = ThreadLocalRandom.current();
                    Location fl = origin.clone().add(rnd.nextDouble(-4, 4), 11 + rnd.nextDouble(0, 3), rnd.nextDouble(-4, 4));
                    Firework fw = w.spawn(fl, Firework.class, f2 -> {
                        FireworkMeta m = f2.getFireworkMeta();
                        m.addEffect(FireworkEffect.builder().with(rnd.nextBoolean() ? FireworkEffect.Type.STAR : FireworkEffect.Type.BALL_LARGE)
                                .withColor(Color.AQUA, Color.WHITE).withFade(Color.BLUE).flicker(true).trail(true).build());
                        m.setPower(0);
                        f2.setFireworkMeta(m);
                        f2.setSilent(false);
                    });
                    fw.detonate();
                }
                if (t == total - 10) sound(origin, "block.amethyst_block.chime", 2f, 1.5f);
                t++;
            }

            private void finish() {
                w.spawnParticle(Particle.TOTEM_OF_UNDYING, gem.isValid() ? gem.getLocation() : origin, 120, 0.6, 0.8, 0.6, 0.3);
                sound(origin, "entity.generic.explode", 0.6f, 1.6f);
                sound(origin, "ui.toast.challenge_complete", 1.2f, 1.4f);
                if (gem.isValid()) gem.remove();
                if (label.isValid()) label.remove();
                animationEntities.remove(gem);
                animationEntities.remove(label);
                cancel();
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    // ---------- обмен токена ----------
    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK)) return;
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!isToken(hand)) return;
        e.setUseItemInHand(Event.Result.DENY);
        e.setCancelled(true);
        // списываем один токен до выдачи наград — защита от дюпа
        if (hand.getAmount() <= 1) p.getInventory().setItemInMainHand(null); else hand.setAmount(hand.getAmount() - 1);
        long currency = Math.max(0, cfg.getLong("redeem.currency", 0));
        long exp = Math.max(0, cfg.getLong("redeem.clan-exp", 0));
        String hatId = cfg.getString("redeem.hat", "");
        if (currency > 0) plugin.economy().deposit(p.getUniqueId(), currency);
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        long gotExp = 0;
        if (c != null && exp > 0) { plugin.levels().addExp(c, exp, "TOKEN"); gotExp = exp; }
        String hatName = "—";
        if (!hatId.isEmpty()) {
            var h = plugin.hats().get(hatId);
            if (h != null) { plugin.hats().give(p.getUniqueId(), hatId); hatName = h.name(); }
        }
        plugin.messages().send(p, "token-redeemed", "currency", String.valueOf(currency), "cur", plugin.bank().currency(), "exp", String.valueOf(gotExp), "hat", hatName);
        if (cfg.getBoolean("broadcast", true)) Bukkit.broadcast(plugin.messages().component("token-redeem-broadcast", "player", p.getName()));
        Location l = p.getLocation();
        p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, l.clone().add(0, 1, 0), 90, 0.5, 0.9, 0.5, 0.3);
        sound(l, "entity.player.levelup", 1.3f, 1.2f);
    }

    // ---------- администрирование ----------
    public Result give(Player target, int amount) {
        if (amount < 1 || amount > 64) return Result.fail("invalid-number");
        giveItem(target, createToken(amount));
        plugin.extra().addTokenLog(target.getUniqueId().toString(), target.getName(), "выдан администратором x" + amount);
        return Result.ok();
    }

    /** Моб с гарантированным токеном: при убийстве игроком токен выпадает всегда (с анимацией). */
    public Result spawnGuaranteed(String mobName, Location at) {
        EntityType et;
        try { et = EntityType.valueOf(mobName.toUpperCase()); } catch (IllegalArgumentException e) { return Result.fail("token-bad-mob"); }
        if (!et.isAlive() || !et.isSpawnable()) return Result.fail("token-bad-mob");
        Entity ent = at.getWorld().spawnEntity(at, et);
        if (!(ent instanceof Mob mob)) { ent.remove(); return Result.fail("token-bad-mob"); }
        mob.getPersistentDataContainer().set(guaranteeKey, PersistentDataType.BYTE, (byte) 1);
        mob.customName(Messages.color("&b&l✦ Токеновый " + et.name().toLowerCase().replace('_', ' ') + " ✦"));
        mob.setCustomNameVisible(true);
        mob.setGlowing(true);
        mob.setRemoveWhenFarAway(false);
        return Result.ok();
    }

    public void test(Player target) { animate(target.getLocation(), target); }

    public void showLog(org.bukkit.command.CommandSender to, int n) {
        plugin.extra().loadTokenLog(Math.max(1, Math.min(50, n)), rows -> {
            plugin.messages().send(to, "token-log-header");
            SimpleDateFormat df = new SimpleDateFormat("dd.MM.yy HH:mm");
            for (var r : rows) to.sendMessage(plugin.messages().component("token-log-line", "date", df.format(new Date(r.ts())), "player", r.name(), "source", r.source()));
        }, r -> Bukkit.getScheduler().runTask(plugin, r));
    }

    public List<String> mobNames() {
        List<String> out = new ArrayList<>();
        for (EntityType t : EntityType.values()) if (t.isAlive() && t.isSpawnable() && t != EntityType.PLAYER) out.add(t.name());
        return out;
    }

    public void shutdown() {
        for (Entity e : new ArrayList<>(animationEntities)) if (e.isValid()) e.remove();
        animationEntities.clear();
    }
}
