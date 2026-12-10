package ru.diamondsmp.clans.manager;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.io.File;
import java.util.*;
import java.util.stream.Collectors;

/** Клановые события: босс, редкий сундук, турнир. Одно событие одновременно. Только главный поток. */
public final class ClanEventManager implements Listener {
    public static final List<String> TYPES = List.of("BOSS", "CHEST", "TOURNAMENT", "RAID", "EXPEDITION", "DEFENSE");

    private static final class Active {
        String type;
        long endAt;
        UUID bossId;
        BossBar bar;
        double bossMax;
        Location chestLoc;
        final Map<Integer, Double> clanDamage = new HashMap<>();
        final Map<UUID, Double> playerDamage = new HashMap<>();
        final Map<Integer, Integer> scores = new HashMap<>();
        final Map<String, Integer> pairKills = new HashMap<>();
        // рейд / экспедиция / оборона
        List<List<String>> waves = new ArrayList<>();
        int waveIdx;
        int waveSize;
        boolean waveStarted;
        final Set<UUID> mobIds = new HashSet<>();
        final Map<Integer, Integer> kills = new HashMap<>();
        Location center;
        double fortressHp, fortressMax, defRadius;
        int fortressClan;
        String fortressName = "";
        final List<Location> checkpoints = new ArrayList<>();
        final Map<Integer, Integer> claimedBy = new HashMap<>();
    }

    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();
    private Active active;
    private long nextAuto;

    public ClanEventManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "events.yml");
        if (!f.exists()) plugin.saveResource("events.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        long iv = cfg.getLong("settings.auto-interval-minutes", 0);
        nextAuto = iv > 0 ? System.currentTimeMillis() + iv * 60_000L : 0;
    }

    public boolean isActive() { return active != null; }
    public String activeType() { return active == null ? null : active.type; }

    public String timeLeft() {
        if (active == null) return "";
        long s = Math.max(0, (active.endAt - System.currentTimeMillis()) / 1000);
        return (s / 60) + " мин " + (s % 60) + " с";
    }

    // ---------- запуск / остановка ----------
    public boolean start(String type) {
        if (active != null) return false;
        type = type.toUpperCase();
        Location loc = randomLocation();
        if (loc == null) return false;
        Active a = new Active();
        a.type = type;
        switch (type) {
            case "BOSS" -> {
                EntityType et;
                try { et = EntityType.valueOf(cfg.getString("boss.entity", "RAVAGER").toUpperCase()); } catch (IllegalArgumentException e) { return false; }
                Entity ent = loc.getWorld().spawnEntity(loc, et);
                if (!(ent instanceof LivingEntity boss)) { ent.remove(); return false; }
                double hp = Math.max(1, cfg.getDouble("boss.health", 1500));
                AttributeInstance attr = boss.getAttribute(Attribute.MAX_HEALTH);
                if (attr != null) attr.setBaseValue(Math.min(hp, 2048));
                boss.setHealth(Math.min(hp, attr != null ? attr.getValue() : hp));
                boss.customName(Messages.color(cfg.getString("boss.name", "&cКлановый босс")));
                boss.setCustomNameVisible(true);
                boss.setRemoveWhenFarAway(false);
                boss.setPersistent(false); // не переживает рестарт сервера
                a.bossId = boss.getUniqueId();
                a.bossMax = boss.getHealth();
                a.endAt = System.currentTimeMillis() + cfg.getLong("boss.duration-minutes", 20) * 60_000L;
                a.bar = BossBar.bossBar(Messages.color(cfg.getString("boss.name", "&cБосс")), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
                Bukkit.getServer().showBossBar(a.bar);
                Bukkit.broadcast(plugin.messages().component("event-boss-start", "x", String.valueOf(loc.getBlockX()), "y", String.valueOf(loc.getBlockY()),
                        "z", String.valueOf(loc.getBlockZ()), "world", loc.getWorld().getName()));
            }
            case "CHEST" -> {
                loc.getBlock().setType(Material.CHEST);
                a.chestLoc = loc.getBlock().getLocation();
                a.endAt = System.currentTimeMillis() + cfg.getLong("chest.duration-minutes", 15) * 60_000L;
                // даём примерные координаты (округление до 50 блоков), чтобы нужно было искать
                Bukkit.broadcast(plugin.messages().component("event-chest-start", "x", String.valueOf(Math.round(loc.getBlockX() / 50.0) * 50),
                        "z", String.valueOf(Math.round(loc.getBlockZ() / 50.0) * 50), "world", loc.getWorld().getName()));
            }
            case "TOURNAMENT" -> {
                long min = cfg.getLong("tournament.duration-minutes", 15);
                a.endAt = System.currentTimeMillis() + min * 60_000L;
                Bukkit.broadcast(plugin.messages().component("event-tournament-start", "minutes", String.valueOf(min)));
            }
            case "RAID" -> {
                a.center = loc;
                a.waves = parseWaves("raid.waves");
                if (a.waves.isEmpty()) return false;
                a.endAt = System.currentTimeMillis() + cfg.getLong("raid.duration-minutes", 20) * 60_000L;
                a.bar = BossBar.bossBar(Messages.color("&c&lРейд"), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
                Bukkit.getServer().showBossBar(a.bar);
                active = a;
                Bukkit.broadcast(plugin.messages().component("event-raid-start", "x", String.valueOf(loc.getBlockX()), "y", String.valueOf(loc.getBlockY()),
                        "z", String.valueOf(loc.getBlockZ()), "world", loc.getWorld().getName()));
                spawnWave(a, "raid", 10);
                return true;
            }
            case "DEFENSE" -> {
                List<String> types = cfg.getStringList("defense.fortress-types").stream().map(String::toUpperCase).collect(Collectors.toList());
                List<ClanTerritoryManager.Def> owned = new ArrayList<>();
                for (var d : plugin.territories().defs())
                    if (types.contains(d.type()) && plugin.territories().ownerId(d.id()) != 0 && Bukkit.getWorld(d.world()) != null) owned.add(d);
                if (owned.isEmpty()) return false;
                var d = owned.get(new Random().nextInt(owned.size()));
                World w = Bukkit.getWorld(d.world());
                a.center = new Location(w, d.x(), w.getHighestBlockYAt((int) d.x(), (int) d.z()) + 1, d.z());
                a.defRadius = d.radius();
                a.fortressClan = plugin.territories().ownerId(d.id());
                a.fortressName = d.name();
                a.fortressMax = a.fortressHp = cfg.getDouble("defense.fortress-hp", 100);
                a.waves = parseWaves("defense.waves");
                if (a.waves.isEmpty()) return false;
                a.endAt = System.currentTimeMillis() + cfg.getLong("defense.duration-minutes", 15) * 60_000L;
                a.bar = BossBar.bossBar(Messages.color("&9Крепость " + d.name()), 1f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
                Bukkit.getServer().showBossBar(a.bar);
                active = a;
                Clan owner = plugin.clans().getClan(a.fortressClan);
                Bukkit.broadcast(plugin.messages().component("event-defense-start", "name", d.name(), "clan", owner == null ? "?" : owner.color + owner.name));
                spawnWave(a, "defense", Math.max(8, d.radius() * 0.8));
                return true;
            }
            case "EXPEDITION" -> {
                int n = Math.max(1, cfg.getInt("expedition.checkpoints", 5));
                StringBuilder hints = new StringBuilder();
                for (int i = 0; i < n; i++) {
                    Location cp = randomLocation();
                    if (cp == null) continue;
                    a.checkpoints.add(cp);
                    spawnMobs(a, cp, cfg.getStringList("expedition.mobs-per-checkpoint"), 5, cfg.getDouble("expedition.health-multiplier", 1.0));
                    if (hints.length() > 0) hints.append("&7, ");
                    hints.append("&fX ").append(Math.round(cp.getBlockX() / 100.0) * 100).append(" Z ").append(Math.round(cp.getBlockZ() / 100.0) * 100);
                }
                if (a.checkpoints.isEmpty()) return false;
                a.endAt = System.currentTimeMillis() + cfg.getLong("expedition.duration-minutes", 25) * 60_000L;
                active = a;
                Bukkit.broadcast(plugin.messages().component("event-expedition-start", "points", hints.toString()));
                return true;
            }
            default -> { return false; }
        }
        active = a;
        return true;
    }

    public void stop() {
        if (active == null) return;
        cleanup(active);
        active = null;
    }

    private void cleanup(Active a) {
        if (a.bar != null) Bukkit.getServer().hideBossBar(a.bar);
        for (UUID id : a.mobIds) {
            Entity me = Bukkit.getEntity(id);
            if (me != null) me.remove();
        }
        a.mobIds.clear();
        if (a.bossId != null) {
            Entity e = Bukkit.getEntity(a.bossId);
            if (e != null) e.remove();
        }
        if (a.chestLoc != null && a.chestLoc.getBlock().getType() == Material.CHEST) a.chestLoc.getBlock().setType(Material.AIR);
    }

    private Location randomLocation() {
        String wn = cfg.getString("settings.center-world", "");
        World w = wn.isEmpty() ? (Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0)) : Bukkit.getWorld(wn);
        if (w == null) return null;
        double cx = cfg.getDouble("settings.center-x", 0), cz = cfg.getDouble("settings.center-z", 0);
        double r = Math.max(10, cfg.getDouble("settings.radius", 200));
        Random rnd = new Random();
        for (int i = 0; i < 20; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2, dist = Math.sqrt(rnd.nextDouble()) * r;
            int x = (int) Math.round(cx + Math.cos(ang) * dist), z = (int) Math.round(cz + Math.sin(ang) * dist);
            int y = w.getHighestBlockYAt(x, z) + 1;
            Location l = new Location(w, x + 0.5, y, z + 0.5);
            Material below = w.getBlockAt(x, y - 1, z).getType();
            if (below != Material.WATER && below != Material.LAVA && l.getBlock().getType().isAir()) return l;
        }
        return null;
    }

    // ---------- цикл (раз в секунду) ----------
    public void tick() {
        long now = System.currentTimeMillis();
        if (active == null) {
            if (nextAuto > 0 && now >= nextAuto) {
                nextAuto = now + cfg.getLong("settings.auto-interval-minutes", 0) * 60_000L;
                List<String> types = cfg.getStringList("settings.auto-types").stream().map(String::toUpperCase).filter(TYPES::contains).collect(Collectors.toList());
                if (!types.isEmpty()) start(types.get(new Random().nextInt(types.size())));
            }
            return;
        }
        Active a = active;
        if (a.type.equals("BOSS")) {
            Entity e = a.bossId == null ? null : Bukkit.getEntity(a.bossId);
            if (e instanceof LivingEntity boss && !boss.isDead()) {
                a.bar.progress((float) Math.max(0, Math.min(1, boss.getHealth() / a.bossMax)));
            }
            // e == null может означать «чанк не загружен», поэтому провал фиксируем только по таймауту
            if (now >= a.endAt) {
                Bukkit.broadcast(plugin.messages().component("event-boss-fail"));
                cleanup(a);
                active = null;
            }
        } else if (a.type.equals("RAID") || a.type.equals("DEFENSE") || a.type.equals("EXPEDITION")) {
            tickMobEvent(a, now);
        } else if (now >= a.endAt) {
            if (a.type.equals("TOURNAMENT")) finishTournament(a);
            else { Bukkit.broadcast(plugin.messages().component("event-chest-fail")); cleanup(a); }
            active = null;
        }
    }

    // ---------- награды ----------
    private void rewardClan(Clan c, long exp, long balance) {
        double mult = 1.0 + plugin.upgrades().effect(c, "event-reward-percent") / 100.0;
        exp = Math.round(exp * mult);
        balance = Math.round(balance * mult);
        if (balance > 0) c.balance = Math.min(plugin.bank().capacity(c), c.balance + balance);
        plugin.clans().repo().saveClan(c);
        if (exp > 0) plugin.levels().addExp(c, exp, "EVENT");
    }

    private void giveItems(Player p, List<String> specs) {
        for (String s : specs) {
            String[] parts = s.split(":");
            Material m = Material.matchMaterial(parts[0]);
            if (m == null) continue;
            int amt = 1;
            try { if (parts.length > 1) amt = Math.max(1, Math.min(64, Integer.parseInt(parts[1]))); } catch (NumberFormatException ignored) { }
            for (ItemStack rest : p.getInventory().addItem(new ItemStack(m, amt)).values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
        }
    }

    private void notifyClan(Clan c, String key, String... kv) {
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, key, kv);
        }
    }

    // ---------- босс ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBossDamage(EntityDamageByEntityEvent e) {
        Active a = active;
        if (a == null || !a.type.equals("BOSS") || !e.getEntity().getUniqueId().equals(a.bossId)) return;
        Player p = null;
        if (e.getDamager() instanceof Player pl) p = pl;
        else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player pl) p = pl;
        if (p == null) return;
        ClanMember m = plugin.clans().getMember(p.getUniqueId());
        if (m == null) return;
        double dmg = Math.min(e.getFinalDamage(), a.bossMax);
        a.clanDamage.merge(m.clanId, dmg, Double::sum);
        a.playerDamage.merge(p.getUniqueId(), dmg, Double::sum);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBossDeath(EntityDeathEvent e) {
        Active a = active;
        if (a == null || !a.type.equals("BOSS") || !e.getEntity().getUniqueId().equals(a.bossId)) return;
        active = null;
        Bukkit.getServer().hideBossBar(a.bar);
        double minClan = cfg.getDouble("boss.min-clan-damage", 100), minPlayer = cfg.getDouble("boss.min-player-damage", 50);
        List<Map.Entry<Integer, Double>> ranking = a.clanDamage.entrySet().stream()
                .filter(en -> en.getValue() >= minClan).sorted(Map.Entry.<Integer, Double>comparingByValue().reversed()).collect(Collectors.toList());
        List<String> topNames = new ArrayList<>();
        List<String> items = cfg.getStringList("boss.items");
        for (int i = 0; i < ranking.size(); i++) {
            Clan c = plugin.clans().getClan(ranking.get(i).getKey());
            if (c == null) continue;
            int place = i + 1;
            ConfigurationSection rs = cfg.getConfigurationSection("boss.places." + place);
            long exp, bal;
            if (rs != null) { exp = rs.getLong("exp"); bal = rs.getLong("balance"); }
            else { exp = cfg.getLong("boss.participation.exp"); bal = cfg.getLong("boss.participation.balance"); }
            rewardClan(c, exp, bal);
            notifyClan(c, "event-boss-reward", "place", String.valueOf(place), "exp", String.valueOf(exp), "balance", String.valueOf(bal));
            plugin.achievements().inc(c, "boss_kills", 1);
            plugin.quests().progress(c, "KILL_BOSS", null, 1);
            plugin.clans().repo().addHistory(c.id, "EVENT", "Босс повержен, место: " + place);
            if (place == 1) plugin.achievements().inc(c, "events_won", 1);
            if (place <= 3) {
                if (topNames.size() < 3) topNames.add("&f" + c.name + " &7(" + Math.round(ranking.get(i).getValue()) + ")");
                for (ClanMember mem : plugin.clans().membersOf(c)) {
                    Player p = Bukkit.getPlayer(mem.uuid);
                    if (p != null && a.playerDamage.getOrDefault(mem.uuid, 0.0) >= minPlayer) giveItems(p, items);
                }
            }
        }
        Bukkit.broadcast(plugin.messages().component("event-boss-end", "top", topNames.isEmpty() ? "&7никто" : String.join("&7, ", topNames)));
    }

    // ---------- сундук ----------
    @EventHandler(priority = EventPriority.HIGH)
    public void onChestOpen(PlayerInteractEvent e) {
        Active a = active;
        if (a == null || !a.type.equals("CHEST") || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.getClickedBlock() == null || !e.getClickedBlock().getLocation().equals(a.chestLoc)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        if (c == null) { plugin.messages().send(p, "event-chest-nonclan"); return; }
        active = null; // сразу снимаем событие: награда выдаётся единожды
        a.chestLoc.getBlock().setType(Material.AIR);
        long exp = cfg.getLong("chest.reward.exp"), bal = cfg.getLong("chest.reward.balance");
        rewardClan(c, exp, bal);
        giveItems(p, cfg.getStringList("chest.reward.items"));
        plugin.achievements().inc(c, "events_won", 1);
        plugin.clans().repo().addHistory(c.id, "EVENT", "Первыми открыли редкий сундук");
        Bukkit.broadcast(plugin.messages().component("event-chest-won", "clan", c.color + c.name));
    }

    // ---------- турнир ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTournamentKill(PlayerDeathEvent e) {
        Active a = active;
        if (a == null || !a.type.equals("TOURNAMENT")) return;
        Player victim = e.getEntity(), killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        ClanMember km = plugin.clans().getMember(killer.getUniqueId()), vm = plugin.clans().getMember(victim.getUniqueId());
        if (km == null || vm == null || km.clanId == vm.clanId || plugin.diplomacy().isAlly(km.clanId, vm.clanId)) return;
        if (killer.getAddress() != null && victim.getAddress() != null
                && killer.getAddress().getAddress().equals(victim.getAddress().getAddress())) return;
        String key = killer.getUniqueId() + ":" + victim.getUniqueId();
        int max = cfg.getInt("tournament.max-kills-per-victim", 3);
        int n = a.pairKills.merge(key, 1, Integer::sum);
        if (n > max) return; // защита от фарма одного игрока
        a.scores.merge(km.clanId, 1, Integer::sum);
    }

    private void finishTournament(Active a) {
        int minScore = cfg.getInt("tournament.min-score", 3);
        List<Map.Entry<Integer, Integer>> ranking = a.scores.entrySet().stream().filter(en -> en.getValue() >= minScore)
                .sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()).limit(3).collect(Collectors.toList());
        if (ranking.isEmpty()) { Bukkit.broadcast(plugin.messages().component("event-tournament-empty")); return; }
        List<String> names = new ArrayList<>();
        for (int i = 0; i < ranking.size(); i++) {
            Clan c = plugin.clans().getClan(ranking.get(i).getKey());
            if (c == null) continue;
            int place = i + 1;
            long exp = cfg.getLong("tournament.places." + place + ".exp"), bal = cfg.getLong("tournament.places." + place + ".balance");
            rewardClan(c, exp, bal);
            notifyClan(c, "event-tournament-reward", "place", String.valueOf(place), "exp", String.valueOf(exp), "balance", String.valueOf(bal));
            plugin.clans().repo().addHistory(c.id, "EVENT", "Турнир: место " + place);
            if (place == 1) plugin.achievements().inc(c, "events_won", 1);
            names.add("&f" + c.name + " &7(" + ranking.get(i).getValue() + ")");
        }
        Bukkit.broadcast(plugin.messages().component("event-tournament-end", "top", String.join("&7, ", names)));
    }

    // ---------- волны мобов (рейд, оборона), экспедиция ----------
    private List<List<String>> parseWaves(String path) {
        List<List<String>> out = new ArrayList<>();
        List<?> raw = cfg.getList(path);
        if (raw == null) return out;
        for (Object o : raw) {
            if (!(o instanceof List<?> l)) continue;
            List<String> w = new ArrayList<>();
            for (Object x : l) w.add(String.valueOf(x));
            out.add(w);
        }
        return out;
    }

    private int spawnMobs(Active a, Location center, List<String> specs, double radius, double hpMult) {
        int spawned = 0;
        World w = center.getWorld();
        Random rnd = new Random();
        for (String spec : specs) {
            String[] parts = spec.split(":");
            EntityType et;
            try { et = EntityType.valueOf(parts[0].trim().toUpperCase()); } catch (IllegalArgumentException e) { continue; }
            int n = 1;
            try { if (parts.length > 1) n = Math.max(1, Math.min(50, Integer.parseInt(parts[1].trim()))); } catch (NumberFormatException ignored) { }
            for (int i = 0; i < n; i++) {
                double ang = rnd.nextDouble() * Math.PI * 2, d = Math.sqrt(rnd.nextDouble()) * radius;
                int x = (int) Math.round(center.getX() + Math.cos(ang) * d), z = (int) Math.round(center.getZ() + Math.sin(ang) * d);
                Location l = new Location(w, x + 0.5, w.getHighestBlockYAt(x, z) + 1, z + 0.5);
                Entity ent = w.spawnEntity(l, et);
                if (!(ent instanceof LivingEntity le)) { ent.remove(); continue; }
                AttributeInstance at = le.getAttribute(Attribute.MAX_HEALTH);
                if (at != null && hpMult != 1.0) {
                    at.setBaseValue(Math.min(1024, at.getBaseValue() * hpMult));
                    le.setHealth(at.getValue());
                }
                le.setRemoveWhenFarAway(false);
                le.setPersistent(false);
                a.mobIds.add(le.getUniqueId());
                spawned++;
            }
        }
        return spawned;
    }

    private void spawnWave(Active a, String section, double radius) {
        a.waveSize = Math.max(1, spawnMobs(a, a.center, a.waves.get(a.waveIdx), radius, cfg.getDouble(section + ".health-multiplier", 1.0)));
        a.waveStarted = true;
        Bukkit.broadcast(plugin.messages().component("event-wave", "wave", String.valueOf(a.waveIdx + 1), "total", String.valueOf(a.waves.size())));
    }

    private List<String> payPlaces(String section, List<Map.Entry<Integer, Integer>> ranking, String label) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < ranking.size() && i < 3; i++) {
            Clan c = plugin.clans().getClan(ranking.get(i).getKey());
            if (c == null) continue;
            int place = i + 1;
            long exp = cfg.getLong(section + ".places." + place + ".exp"), bal = cfg.getLong(section + ".places." + place + ".balance");
            rewardClan(c, exp, bal);
            notifyClan(c, "event-place-reward", "type", label, "place", String.valueOf(place), "exp", String.valueOf(exp), "balance", String.valueOf(bal));
            plugin.clans().repo().addHistory(c.id, "EVENT", label + ": место " + place);
            if (place == 1) plugin.achievements().inc(c, "events_won", 1);
            names.add("&f" + c.name + " &7(" + ranking.get(i).getValue() + ")");
        }
        return names;
    }

    private void tickMobEvent(Active a, long now) {
        a.mobIds.removeIf(id -> {
            Entity me = Bukkit.getEntity(id);
            return me != null && me.isDead();
        });
        switch (a.type) {
            case "RAID" -> {
                if (a.waveStarted && a.mobIds.isEmpty()) {
                    a.waveIdx++;
                    if (a.waveIdx >= a.waves.size()) { finishRaid(a, true); return; }
                    spawnWave(a, "raid", 10);
                }
                a.bar.name(Messages.color("&c&lРейд — волна " + (a.waveIdx + 1) + "/" + a.waves.size() + " &7(врагов: " + a.mobIds.size() + ")"));
                a.bar.progress((float) Math.max(0, Math.min(1, a.mobIds.size() / (double) a.waveSize)));
                if (now >= a.endAt) finishRaid(a, false);
            }
            case "DEFENSE" -> {
                int inside = 0;
                double r2 = a.defRadius * a.defRadius;
                for (UUID id : a.mobIds) {
                    Entity me = Bukkit.getEntity(id);
                    if (me == null || me.isDead() || !me.getWorld().equals(a.center.getWorld())) continue;
                    double dx = me.getLocation().getX() - a.center.getX(), dz = me.getLocation().getZ() - a.center.getZ();
                    if (dx * dx + dz * dz <= r2) inside++;
                }
                a.fortressHp = Math.max(0, a.fortressHp - inside * cfg.getDouble("defense.damage-per-mob-per-second", 0.4));
                a.bar.name(Messages.color("&9Крепость " + a.fortressName + " &7— прочность " + Math.round(a.fortressHp) + " | волна " + (a.waveIdx + 1) + "/" + a.waves.size()));
                a.bar.progress((float) Math.max(0, Math.min(1, a.fortressHp / a.fortressMax)));
                if (a.fortressHp <= 0) { finishDefense(a, false); return; }
                if (a.waveStarted && a.mobIds.isEmpty()) {
                    a.waveIdx++;
                    if (a.waveIdx >= a.waves.size()) { finishDefense(a, true); return; }
                    spawnWave(a, "defense", Math.max(8, a.defRadius * 0.8));
                }
                if (now >= a.endAt) finishDefense(a, false);
            }
            case "EXPEDITION" -> {
                double r = cfg.getDouble("expedition.claim-radius", 6), r2 = r * r;
                for (int i = 0; i < a.checkpoints.size(); i++) {
                    if (a.claimedBy.containsKey(i)) continue;
                    Location cp = a.checkpoints.get(i);
                    cp.getWorld().spawnParticle(Particle.END_ROD, cp.clone().add(0, 1, 0), 8, 0.3, 1.5, 0.3, 0.01);
                    for (Player p : cp.getWorld().getPlayers()) {
                        if (p.isDead() || p.getLocation().distanceSquared(cp) > r2) continue;
                        ClanMember m = plugin.clans().getMember(p.getUniqueId());
                        Clan c = m == null ? null : plugin.clans().getClan(m.clanId);
                        if (c == null) continue;
                        a.claimedBy.put(i, c.id);
                        Bukkit.broadcast(plugin.messages().component("event-expedition-claim", "clan", c.color + c.name,
                                "done", String.valueOf(a.claimedBy.size()), "total", String.valueOf(a.checkpoints.size())));
                        break;
                    }
                }
                if (a.claimedBy.size() >= a.checkpoints.size() || now >= a.endAt) finishExpedition(a);
            }
            default -> { }
        }
    }

    private void finishRaid(Active a, boolean cleared) {
        active = null;
        int min = cfg.getInt("raid.min-clan-kills", 5);
        List<Map.Entry<Integer, Integer>> ranking = a.kills.entrySet().stream().filter(en -> en.getValue() >= min)
                .sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()).collect(Collectors.toList());
        cleanup(a);
        List<String> names = payPlaces("raid", ranking, "Рейд");
        Bukkit.broadcast(plugin.messages().component("event-raid-end", "result", cleared ? "все волны отбиты" : "время вышло",
                "top", names.isEmpty() ? "&7никто" : String.join("&7, ", names)));
    }

    private void finishExpedition(Active a) {
        active = null;
        Map<Integer, Integer> perClan = new HashMap<>();
        for (int cid : a.claimedBy.values()) perClan.merge(cid, 1, Integer::sum);
        List<Map.Entry<Integer, Integer>> ranking = perClan.entrySet().stream()
                .sorted(Map.Entry.<Integer, Integer>comparingByValue().reversed()).collect(Collectors.toList());
        cleanup(a);
        List<String> names = payPlaces("expedition", ranking, "Экспедиция");
        Bukkit.broadcast(plugin.messages().component("event-expedition-end", "top", names.isEmpty() ? "&7никто" : String.join("&7, ", names)));
    }

    private void finishDefense(Active a, boolean success) {
        active = null;
        cleanup(a);
        Clan owner = plugin.clans().getClan(a.fortressClan);
        if (owner == null) return;
        String oname = owner.color + owner.name;
        if (success) {
            rewardClan(owner, cfg.getLong("defense.reward.exp"), cfg.getLong("defense.reward.balance"));
            plugin.achievements().inc(owner, "events_won", 1);
            plugin.clans().repo().addHistory(owner.id, "EVENT", "Оборона крепости " + a.fortressName + ": успех");
            int min = cfg.getInt("defense.helper.min-kills", 5);
            long helperExp = cfg.getLong("defense.helper.exp", 0);
            for (Map.Entry<Integer, Integer> en : a.kills.entrySet()) {
                Clan h = plugin.clans().getClan(en.getKey());
                if (h == null || h.id == owner.id || en.getValue() < min) continue;
                rewardClan(h, helperExp, 0);
            }
            Bukkit.broadcast(plugin.messages().component("event-defense-win", "name", a.fortressName, "clan", oname));
        } else {
            long pen = Math.min(cfg.getLong("defense.penalty-max", 0), owner.balance * Math.max(0, cfg.getInt("defense.penalty-percent", 0)) / 100);
            owner.balance = Math.max(0, owner.balance - pen);
            plugin.clans().repo().saveClan(owner);
            plugin.clans().repo().addHistory(owner.id, "EVENT", "Оборона крепости " + a.fortressName + ": провал (потеряно " + pen + ")");
            Bukkit.broadcast(plugin.messages().component("event-defense-lose", "name", a.fortressName, "clan", oname));
        }
    }

    /** Мобы событий: без дропа и опыта (защита от фарма); засчитываем убийство клану. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEventMobDeath(EntityDeathEvent e) {
        Active a = active;
        if (a == null || !a.mobIds.remove(e.getEntity().getUniqueId())) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        Player k = e.getEntity().getKiller();
        if (k == null) return;
        ClanMember m = plugin.clans().getMember(k.getUniqueId());
        if (m != null) a.kills.merge(m.clanId, 1, Integer::sum);
    }
}
