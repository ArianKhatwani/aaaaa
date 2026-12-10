package ru.diamondsmp.clans.manager;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Result;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Адвент-календарь: награды по дням (advent.yml). Работает, пока открыта новогодняя косметика и идёт сезон. */
public final class AdventManager {
    public enum State { CLAIMED, TODAY, PAST, FUTURE }

    private final DiamondClans plugin;
    private YamlConfiguration cfg = new YamlConfiguration();
    private final Set<String> claims = ConcurrentHashMap.newKeySet();
    private ZoneId zone = ZoneId.systemDefault();

    public AdventManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "advent.yml");
        if (!f.exists()) plugin.saveResource("advent.yml", false);
        cfg = YamlConfiguration.loadConfiguration(f);
        String tz = cfg.getString("settings.timezone", "");
        try { zone = tz.isBlank() ? ZoneId.systemDefault() : ZoneId.of(tz); }
        catch (Exception e) { plugin.getLogger().warning("advent.yml: неверный часовой пояс '" + tz + "', используется системный"); zone = ZoneId.systemDefault(); }
    }

    public void init(Set<String> rows) { claims.clear(); claims.addAll(rows); }

    public boolean commandAllowed() { return cfg.getBoolean("settings.allow-command", true); }

    public LocalDate today() { return LocalDate.now(zone); }

    private LocalDate parse(String key, String def, int year) {
        String s = cfg.getString(key, def);
        try {
            String[] p = s.split("-");
            return LocalDate.of(year, Integer.parseInt(p[0]), Integer.parseInt(p[1]));
        } catch (Exception e) {
            String[] p = def.split("-");
            return LocalDate.of(year, Integer.parseInt(p[0]), Integer.parseInt(p[1]));
        }
    }

    public LocalDate startDate() { return parse("settings.start", "12-01", today().getYear()); }
    public LocalDate endDate() { return parse("settings.end", "12-25", today().getYear()); }
    public int totalDays() { return (int) ChronoUnit.DAYS.between(startDate(), endDate()) + 1; }
    public boolean seasonActive() { LocalDate t = today(); return !t.isBefore(startDate()) && !t.isAfter(endDate()); }

    /** Номер сегодняшнего дня адвента (0 — до начала, total+1 — после окончания). */
    public int currentDay() {
        LocalDate t = today();
        if (t.isBefore(startDate())) return 0;
        if (t.isAfter(endDate())) return totalDays() + 1;
        return (int) ChronoUnit.DAYS.between(startDate(), t) + 1;
    }

    public LocalDate dateOf(int day) { return startDate().plusDays(day - 1L); }

    private String key(UUID u, int day) { return u + ":" + today().getYear() + ":" + day; }

    public boolean claimed(UUID u, int day) { return claims.contains(key(u, day)); }

    public State state(UUID u, int day) {
        if (claimed(u, day)) return State.CLAIMED;
        int cur = currentDay();
        if (day == cur) return State.TODAY;
        return day < cur ? State.PAST : State.FUTURE;
    }

    /** Для цвета дверок на календаре у снеговика: 0 — будущее, 1 — сегодня, 2 — прошло. */
    public int doorState(int day) {
        int cur = currentDay();
        return day == cur ? 1 : day < cur ? 2 : 0;
    }

    public String describe(int day) {
        ConfigurationSection d = cfg.getConfigurationSection("days." + day);
        if (d == null) return "—";
        List<String> parts = new ArrayList<>();
        long cur = d.getLong("currency", 0);
        if (cur > 0) parts.add(cur + " " + plugin.bank().currency());
        String hat = d.getString("hat", "");
        if (!hat.isEmpty()) { var h = plugin.hats().get(hat); parts.add("убор «" + (h == null ? hat : h.name()) + "»"); }
        for (String it : d.getStringList("items")) {
            String[] p = it.split(":");
            parts.add(p[0].toLowerCase().replace('_', ' ') + (p.length > 1 ? " ×" + p[1] : ""));
        }
        return parts.isEmpty() ? "—" : String.join(", ", parts);
    }

    public Result claim(Player p, int day) {
        if (!plugin.newYear().isOpen() || !seasonActive()) return Result.fail("advent-closed");
        if (day < 1 || day > totalDays()) return Result.fail("advent-closed");
        int cur = currentDay();
        if (day > cur) return Result.fail("advent-future", "date", dateOf(day).format(DateTimeFormatter.ofPattern("dd.MM")));
        if (claimed(p.getUniqueId(), day)) return Result.fail("advent-claimed");
        if (day < cur && !cfg.getBoolean("settings.allow-past-days", true)) return Result.fail("advent-late-off");
        ConfigurationSection d = cfg.getConfigurationSection("days." + day);
        long currency = d == null ? 0 : Math.max(0, d.getLong("currency", 0));
        if (currency > 0 && !plugin.economy().deposit(p.getUniqueId(), currency)) return Result.fail("bank-overflow");
        // отмечаем получение до выдачи остального — защита от повторной награды
        claims.add(key(p.getUniqueId(), day));
        plugin.extra().saveAdventClaim(p.getUniqueId().toString(), today().getYear(), day);
        if (d != null) {
            String hat = d.getString("hat", "");
            if (!hat.isEmpty() && plugin.hats().give(p.getUniqueId(), hat)) {
                var h = plugin.hats().get(hat);
                plugin.messages().send(p, "hat-given", "name", h == null ? hat : h.name());
            }
            for (String spec : d.getStringList("items")) {
                String[] parts = spec.split(":");
                Material m = Material.matchMaterial(parts[0]);
                if (m == null) continue;
                int amt = 1;
                try { if (parts.length > 1) amt = Math.max(1, Math.min(64, Integer.parseInt(parts[1]))); } catch (NumberFormatException ignored) { }
                for (ItemStack rest : p.getInventory().addItem(new ItemStack(m, amt)).values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
            }
        }
        plugin.messages().send(p, "advent-reward", "day", String.valueOf(day), "reward", describe(day));
        return Result.ok();
    }
}
