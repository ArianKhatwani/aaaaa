package ru.diamondsmp.clans.manager;

import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.util.*;

/** Косметика: эмблема, эффекты, оформление GUI, клановый баннер/флаг. Боевых преимуществ не даёт. */
public final class ClanCosmeticsManager {
    public record Emblem(String id, String name, Material icon) {}
    public record Effect(String id, String name, Particle particle, int minLevel) {}
    public record Filler(Material material, String name, int minLevel) {}

    private final DiamondClans plugin;
    private final Map<String, Emblem> emblems = new LinkedHashMap<>();
    private final Map<String, Effect> effects = new LinkedHashMap<>();
    private final Map<Material, Filler> fillers = new LinkedHashMap<>();
    private final Map<UUID, Long> bannerCooldown = new HashMap<>();
    private String defaultEffect = "totem";
    private long bannerCost = 0;
    private long bannerCooldownMs = 3_600_000L;

    public ClanCosmeticsManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "cosmetics.yml");
        if (!f.exists()) plugin.saveResource("cosmetics.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        emblems.clear(); effects.clear(); fillers.clear();
        ConfigurationSection es = y.getConfigurationSection("emblems");
        if (es != null) for (String id : es.getKeys(false)) {
            Material m = Material.matchMaterial(es.getString(id + ".icon", "PAPER"));
            emblems.put(id, new Emblem(id, es.getString(id + ".name", id), m != null ? m : Material.PAPER));
        }
        ConfigurationSection fs = y.getConfigurationSection("effects");
        if (fs != null) for (String id : fs.getKeys(false)) {
            try {
                effects.put(id, new Effect(id, fs.getString(id + ".name", id), Particle.valueOf(fs.getString(id + ".particle", "TOTEM_OF_UNDYING")), fs.getInt(id + ".min-level", 1)));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("cosmetics.yml: неизвестная частица у эффекта " + id);
            }
        }
        ConfigurationSection gs = y.getConfigurationSection("gui-fillers");
        if (gs != null) for (String id : gs.getKeys(false)) {
            Material m = Material.matchMaterial(id);
            if (m != null) fillers.put(m, new Filler(m, gs.getString(id + ".name", id), gs.getInt(id + ".min-level", 1)));
        }
        defaultEffect = y.getString("default-effect", "totem");
        bannerCost = Math.max(0, y.getLong("banner.cost", 0));
        bannerCooldownMs = Math.max(0, y.getLong("banner.cooldown-seconds", 3600)) * 1000L;
    }

    public Collection<Emblem> emblems() { return emblems.values(); }
    public Collection<Effect> effects() { return effects.values(); }
    public Collection<Filler> fillers() { return fillers.values(); }
    public Emblem emblemById(String id) { return emblems.get(id); }

    public Material emblem(Clan c) {
        Emblem e = emblems.get(c.meta.getOrDefault("emblem", ""));
        return e != null ? e.icon() : Material.DIAMOND;
    }

    public Result setEmblem(Clan c, String id) {
        Emblem e = emblems.get(id.toLowerCase());
        if (e == null) return Result.fail("cosmetic-emblem-unknown", "list", String.join(", ", emblems.keySet()));
        setMeta(c, "emblem", e.id());
        return Result.ok();
    }

    public Effect selectedEffect(Clan c) {
        Effect e = effects.get(c.meta.getOrDefault("effect", defaultEffect));
        if (e == null || c.level < e.minLevel()) e = effects.get(defaultEffect);
        return e;
    }

    public Particle particle(Clan c) {
        Effect e = selectedEffect(c);
        return e != null ? e.particle() : Particle.TOTEM_OF_UNDYING;
    }

    public Result setEffect(Clan c, String id) {
        Effect e = effects.get(id.toLowerCase());
        if (e == null) return Result.fail("cosmetic-emblem-unknown", "list", String.join(", ", effects.keySet()));
        if (c.level < e.minLevel()) return Result.fail("cosmetic-effect-locked", "level", String.valueOf(e.minLevel()));
        setMeta(c, "effect", e.id());
        return Result.ok();
    }

    public Material filler(Clan c) {
        Material m = Material.matchMaterial(c.meta.getOrDefault("filler", "BLACK_STAINED_GLASS_PANE"));
        Filler f = m == null ? null : fillers.get(m);
        return f != null && c.level >= f.minLevel() ? m : Material.BLACK_STAINED_GLASS_PANE;
    }

    public Result setFiller(Clan c, Material m) {
        Filler f = fillers.get(m);
        if (f == null) return Result.fail("unknown-command");
        if (c.level < f.minLevel()) return Result.fail("cosmetic-effect-locked", "level", String.valueOf(f.minLevel()));
        setMeta(c, "filler", m.name());
        return Result.ok();
    }

    /** Эффект вокруг игрока (повышение уровня, победа). */
    public void play(Player p, Clan c, int count) {
        p.getWorld().spawnParticle(particle(c), p.getLocation().add(0, 1, 0), count, 0.6, 0.8, 0.6, 0.12);
    }

    private void setMeta(Clan c, String k, String v) {
        c.meta.put(k, v);
        plugin.extra().saveMeta(c.id, k, v);
    }

    // ---------- баннер / флаг ----------
    public Result saveBanner(Player p, Clan c) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType().isAir() || !Tag.BANNERS.isTagged(hand.getType())) return Result.fail("cosmetic-banner-hold");
        ItemStack one = hand.clone();
        one.setAmount(1);
        setMeta(c, "banner", Base64.getEncoder().encodeToString(one.serializeAsBytes()));
        return Result.ok();
    }

    public Result giveBanner(Player p, Clan c) {
        String data = c.meta.get("banner");
        if (data == null) return Result.fail("cosmetic-banner-none");
        long now = System.currentTimeMillis();
        long last = bannerCooldown.getOrDefault(p.getUniqueId(), 0L);
        if (now - last < bannerCooldownMs)
            return Result.fail("cosmetic-banner-cooldown", "minutes", String.valueOf((bannerCooldownMs - (now - last)) / 60_000L + 1));
        if (p.getInventory().firstEmpty() == -1) return Result.fail("market-inv-full");
        if (bannerCost > 0 && !plugin.economy().withdraw(p.getUniqueId(), bannerCost))
            return Result.fail("not-enough-money", "cost", String.valueOf(bannerCost), "currency", plugin.getConfig().getString("economy.currency-name", ""));
        ItemStack it;
        try {
            it = ItemStack.deserializeBytes(Base64.getDecoder().decode(data));
        } catch (Exception ex) {
            if (bannerCost > 0) plugin.economy().deposit(p.getUniqueId(), bannerCost);
            return Result.fail("cosmetic-banner-none");
        }
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Messages.color("&f⚑ Флаг клана " + c.color + c.tag));
        it.setItemMeta(meta);
        p.getInventory().addItem(it);
        bannerCooldown.put(p.getUniqueId(), now);
        return Result.ok();
    }
}
