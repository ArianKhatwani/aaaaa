package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/** Рейтинги кланов + API/интеграция голограмм. */
public final class ClanRankingManager {
    /** Интерфейс для внешних плагинов голограмм: получает готовые строки. */
    public interface HologramIntegration {
        void update(String hologramId, List<String> lines);
    }

    public record Entry(Clan clan, long value) {}

    public record Category(String id, String name, ToLongFunction<Clan> value) {}

    private final DiamondClans plugin;
    private final Map<String, Category> categories = new LinkedHashMap<>();
    private final List<HologramIntegration> integrations = new CopyOnWriteArrayList<>();

    public ClanRankingManager(DiamondClans plugin) {
        this.plugin = plugin;
        add("level", "По уровню", c -> c.level * 1_000_000_000L + Math.min(c.totalExp, 999_999_999L));
        add("wins", "По победам", c -> c.wins);
        add("kills", "По убийствам", c -> c.kills);
        add("territories", "По территориям", c -> plugin.territories().countOwned(c.id));
        add("wealth", "По богатству", c -> c.balance);
        add("exp", "По опыту", c -> c.totalExp);
        add("war_points", "По очкам войны", c -> c.warPoints);
        add("achievements", "По достижениям", c -> c.achievements.size());
    }

    private void add(String id, String name, ToLongFunction<Clan> f) { categories.put(id, new Category(id, name, f)); }

    public Collection<Category> categories() { return categories.values(); }
    public Category category(String id) { return id == null ? null : categories.get(id.toLowerCase()); }

    /** Публичное API: ТОП-N по категории. */
    public List<Entry> top(String category, int n) {
        Category cat = category(category);
        if (cat == null) return List.of();
        return plugin.clans().allClans().stream()
                .map(c -> new Entry(c, cat.value().applyAsLong(c)))
                .sorted(Comparator.comparingLong(Entry::value).reversed())
                .limit(n).collect(Collectors.toList());
    }

    /** Значение для показа (для уровня — сам уровень). */
    public String display(String category, Entry e) {
        if (category.equals("level")) return "ур. " + e.clan().level;
        return String.valueOf(e.value());
    }

    public void registerHologramIntegration(HologramIntegration i) { integrations.add(i); }
    public void unregisterHologramIntegration(HologramIntegration i) { integrations.remove(i); }

    public void pushHolograms() {
        if (integrations.isEmpty()) return;
        ConfigurationSection s = plugin.getConfig().getConfigurationSection("rankings.holograms");
        if (s == null) return;
        for (String id : s.getKeys(false)) {
            String cat = s.getString(id + ".category", "level");
            int size = s.getInt(id + ".size", 10);
            Category c = category(cat);
            if (c == null) continue;
            List<String> lines = new ArrayList<>();
            lines.add("&6ТОП кланов — " + c.name());
            int i = 1;
            for (Entry e : top(cat, size)) {
                lines.add("&e#" + i++ + " &f" + e.clan().name + " &8[" + e.clan().color + e.clan().tag + "&8] &7" + display(cat, e));
            }
            for (HologramIntegration h : integrations) {
                try { h.update(id, lines); } catch (Throwable t) { plugin.getLogger().warning("Ошибка интеграции голограмм: " + t); }
            }
        }
    }

    public void startTimer() {
        long ticks = Math.max(5, plugin.getConfig().getLong("rankings.holograms-update-seconds", 60)) * 20L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::pushHolograms, ticks, ticks);
    }
}
