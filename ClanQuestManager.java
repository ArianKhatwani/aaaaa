package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.QuestInstance;

import java.io.File;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Клановые задания (quests.yml): ежедневные, еженедельные, сезонные. Только главный поток. */
public final class ClanQuestManager {
    public static final List<String> PERIODS = List.of("daily", "weekly", "seasonal", "trial");

    public record Template(String id, String period, String name, String type, Set<String> keys, long target,
                           Material icon, long exp, long balance, int points) {}

    private final DiamondClans plugin;
    private final Map<String, Map<String, Template>> templates = new LinkedHashMap<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private int seasonDays = 30;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Set<QuestInstance> dirty = ConcurrentHashMap.newKeySet();
    private final Set<Material> trackedMaterials = new HashSet<>();

    public ClanQuestManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "quests.yml");
        if (!f.exists()) plugin.saveResource("quests.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        templates.clear();
        trackedMaterials.clear();
        counts.put("daily", y.getInt("settings.daily-count", 3));
        counts.put("weekly", y.getInt("settings.weekly-count", 2));
        counts.put("seasonal", y.getInt("settings.seasonal-count", 1));
        counts.put("trial", y.getInt("settings.trial-count", 2));
        seasonDays = Math.max(1, y.getInt("settings.season-length-days", 30));
        for (String period : PERIODS) {
            Map<String, Template> map = new LinkedHashMap<>();
            ConfigurationSection s = y.getConfigurationSection("templates." + period);
            if (s != null) for (String id : s.getKeys(false)) {
                ConfigurationSection t = s.getConfigurationSection(id);
                if (t == null) continue;
                Set<String> keys = new HashSet<>();
                for (String k : t.getStringList("keys")) keys.add(k.toUpperCase());
                String type = t.getString("type", "").toUpperCase();
                if (type.equals("MINE") || type.equals("SMELT")) {
                    for (String k : keys) { Material m = Material.matchMaterial(k); if (m != null) trackedMaterials.add(m); }
                }
                Material icon = Material.matchMaterial(t.getString("icon", "PAPER"));
                map.put(id, new Template(id, period, t.getString("name", id), type, keys, Math.max(1, t.getLong("target", 1)),
                        icon != null ? icon : Material.PAPER, Math.max(0, t.getLong("rewards.exp", 0)),
                        Math.max(0, t.getLong("rewards.balance", 0)), Math.max(0, t.getInt("rewards.points", 0))));
            }
            templates.put(period, map);
        }
    }

    public void init(ExtraRepository.Extra extra) {
        nextId.set(extra.maxQuestId() + 1);
        for (QuestInstance q : extra.quests()) {
            Clan c = plugin.clans().getClan(q.clanId);
            if (c != null) c.quests.add(q);
        }
    }

    public Template template(String period, String id) {
        Map<String, Template> m = templates.get(period);
        return m == null ? null : m.get(id);
    }

    public boolean isTracked(Material m) { return trackedMaterials.contains(m); }

    private long periodEnd(String period, long now) {
        ZoneId z = ZoneId.systemDefault();
        LocalDate today = LocalDate.ofInstant(Instant.ofEpochMilli(now), z);
        LocalDate end = switch (period) {
            case "daily" -> today.plusDays(1);
            case "weekly", "trial" -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
            default -> {
                long season = today.toEpochDay() / seasonDays;
                yield LocalDate.ofEpochDay((season + 1) * seasonDays);
            }
        };
        return end.atStartOfDay(z).toInstant().toEpochMilli();
    }

    /** Убирает истёкшие задания и добирает недостающие. */
    public void ensure(Clan c) {
        long now = System.currentTimeMillis();
        for (QuestInstance q : c.quests) {
            if (q.expiresAt <= now) {
                c.quests.remove(q);
                dirty.remove(q);
                plugin.extra().deleteQuest(q.id);
            }
        }
        for (String period : PERIODS) {
            Map<String, Template> pool = templates.getOrDefault(period, Map.of());
            int want = counts.getOrDefault(period, 0);
            if (period.equals("trial") && plugin.upgrades().effect(c, "trial-access") < 1) want = 0;
            Set<String> used = new HashSet<>();
            int have = 0;
            for (QuestInstance q : c.quests) if (q.period.equals(period)) { have++; used.add(q.template); }
            if (have >= want) continue;
            List<Template> candidates = new ArrayList<>();
            for (Template t : pool.values()) if (!used.contains(t.id())) candidates.add(t);
            Collections.shuffle(candidates);
            for (int i = 0; i < candidates.size() && have < want; i++, have++) {
                Template t = candidates.get(i);
                QuestInstance q = new QuestInstance(nextId.getAndIncrement(), c.id, period, t.id(), 0, t.target(), periodEnd(period, now), false, "");
                c.quests.add(q);
                plugin.extra().saveQuest(q);
            }
        }
    }

    public void tick() {
        for (Clan c : plugin.clans().allClans()) ensure(c);
        flush();
    }

    public void flush() {
        for (QuestInstance q : new ArrayList<>(dirty)) {
            dirty.remove(q);
            plugin.extra().saveQuest(q);
        }
    }

    /** Общий вызов прогресса. key — материал/тип моба (может быть null). */
    public void progress(Clan c, String type, String key, long amount) {
        if (c == null || amount <= 0) return;
        long now = System.currentTimeMillis();
        for (QuestInstance q : c.quests) {
            if (q.completed || q.expiresAt <= now) continue;
            Template t = template(q.period, q.template);
            if (t == null || !t.type().equals(type)) continue;
            if (!t.keys().isEmpty() && (key == null || !t.keys().contains(key.toUpperCase()))) continue;
            q.progress = Math.min(q.target, q.progress + amount);
            if (q.progress >= q.target) complete(c, q, t); else dirty.add(q);
        }
    }

    public void progressBiome(Clan c, String biomeKey) {
        long now = System.currentTimeMillis();
        for (QuestInstance q : c.quests) {
            if (q.completed || q.expiresAt <= now) continue;
            Template t = template(q.period, q.template);
            if (t == null || !t.type().equals("EXPLORE_BIOMES")) continue;
            Set<String> seen = new LinkedHashSet<>();
            if (!q.data.isEmpty()) seen.addAll(Arrays.asList(q.data.split(",")));
            if (!seen.add(biomeKey)) continue;
            q.data = String.join(",", seen);
            q.progress = Math.min(q.target, seen.size());
            if (q.progress >= q.target) complete(c, q, t); else dirty.add(q);
        }
    }

    private void complete(Clan c, QuestInstance q, Template t) {
        if (q.completed) return; // защита от повторной награды
        q.completed = true;
        dirty.remove(q);
        plugin.extra().saveQuest(q);
        double mult = 1.0 + plugin.upgrades().effect(c, "quest-reward-percent") / 100.0;
        long qExp = Math.round(t.exp() * mult), qBal = Math.round(t.balance() * mult);
        if (qBal > 0) c.balance = Math.min(plugin.bank().capacity(c), c.balance + qBal);
        c.points += t.points();
        plugin.clans().repo().saveClan(c);
        plugin.clans().repo().addHistory(c.id, "QUEST", "Задание выполнено: " + t.name().replaceAll("&.", ""));
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player p = Bukkit.getPlayer(m.uuid);
            if (p != null) plugin.messages().send(p, "quest-completed", "name", t.name(), "exp", String.valueOf(qExp),
                    "balance", String.valueOf(qBal), "points", String.valueOf(t.points()));
        }
        if (qExp > 0) plugin.levels().addExp(c, qExp, "QUEST");
        plugin.achievements().inc(c, "quests_completed", 1);
    }
}
