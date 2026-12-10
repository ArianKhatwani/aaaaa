package ru.diamondsmp.clans.manager;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;
import ru.diamondsmp.clans.model.Role;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Роли и права. Встроенные роли — roles.yml. Каждый клан может создавать собственные роли
 * (id вида c<clanId>_<slug>) и менять права любых ролей, кроме лидера (переопределения хранятся по клану).
 */
public final class ClanRoleManager {
    public static final List<String> PERMISSIONS = List.of("invite", "kick", "edit_description", "manage_treasury", "start_quests",
            "declare_war", "accept_war", "manage_diplomacy", "buy_upgrades", "manage_territories", "manage_roles", "manage_cosmetics");

    private final DiamondClans plugin;
    private final Map<String, Role> roles = new LinkedHashMap<>();
    private final Map<String, Role> custom = new ConcurrentHashMap<>();
    private final Map<Integer, Map<String, Set<String>>> overrides = new ConcurrentHashMap<>();
    private String defaultRole = "newbie";
    private String leaderRole = "leader";

    public ClanRoleManager(DiamondClans plugin) { this.plugin = plugin; }

    public void load() {
        File f = new File(plugin.getDataFolder(), "roles.yml");
        if (!f.exists()) plugin.saveResource("roles.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        roles.clear();
        defaultRole = y.getString("default-role", "newbie");
        leaderRole = y.getString("leader-role", "leader");
        ConfigurationSection sec = y.getConfigurationSection("roles");
        if (sec != null) {
            for (String id : sec.getKeys(false)) {
                ConfigurationSection r = sec.getConfigurationSection(id);
                if (r == null) continue;
                roles.put(id, new Role(id, r.getString("name", id), r.getString("symbol", ""),
                        r.getString("color", "&f"), r.getInt("priority", 0),
                        new HashSet<>(r.getStringList("permissions"))));
            }
        }
        if (!roles.containsKey(defaultRole) || !roles.containsKey(leaderRole)) {
            plugin.getLogger().severe("roles.yml: отсутствуют default-role или leader-role!");
        }
    }

    /** Загрузка собственных ролей и переопределений прав из БД (при старте). */
    public void init(List<ExtraRepository.RoleRow> rows, List<ExtraRepository.RolePermRow> perms) {
        custom.clear();
        overrides.clear();
        for (ExtraRepository.RoleRow r : rows) {
            if (plugin.clans().getClan(r.clanId()) == null) continue;
            custom.put(r.roleId(), new Role(r.roleId(), r.name(), r.symbol(), r.color(), r.priority(), parse(r.perms())));
        }
        for (ExtraRepository.RolePermRow r : perms) {
            if (plugin.clans().getClan(r.clanId()) == null) continue;
            if (custom.containsKey(r.roleId()) || roles.containsKey(r.roleId()))
                overrides.computeIfAbsent(r.clanId(), k -> new ConcurrentHashMap<>()).put(r.roleId(), parse(r.perms()));
        }
    }

    private static Set<String> parse(String csv) {
        Set<String> s = new LinkedHashSet<>();
        if (csv != null && !csv.isBlank()) for (String p : csv.split(",")) if (PERMISSIONS.contains(p.trim())) s.add(p.trim());
        return s;
    }

    // ---------- чтение ----------
    public Role get(String id) {
        Role r = roles.get(id);
        if (r != null) return r;
        r = custom.get(id);
        return r != null ? r : roles.get(defaultRole);
    }

    public boolean exists(String id) { return roles.containsKey(id) || custom.containsKey(id); }
    public boolean isBuiltin(String id) { return roles.containsKey(id); }
    public Collection<Role> all() { return roles.values(); }
    public String defaultRoleId() { return defaultRole; }
    public String leaderRoleId() { return leaderRole; }

    /** Роль доступна клану: встроенная или собственная роль этого клана. */
    public boolean availableTo(int clanId, String id) {
        return roles.containsKey(id) || id.startsWith("c" + clanId + "_") && custom.containsKey(id);
    }

    public List<Role> forClan(int clanId) {
        List<Role> out = new ArrayList<>(roles.values());
        for (Role r : custom.values()) if (r.id().startsWith("c" + clanId + "_")) out.add(r);
        out.sort(Comparator.comparingInt(Role::priority).reversed());
        return out;
    }

    /** Права роли в клане с учётом переопределений. */
    public Set<String> permsOf(int clanId, String roleId) {
        if (roleId.equals(leaderRole)) return new LinkedHashSet<>(PERMISSIONS);
        Map<String, Set<String>> ov = overrides.get(clanId);
        if (ov != null && ov.containsKey(roleId)) return ov.get(roleId);
        Role r = get(roleId);
        if (r.permissions().contains("*")) return new LinkedHashSet<>(PERMISSIONS);
        return r.permissions().stream().filter(PERMISSIONS::contains).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public boolean has(ClanMember m, String permission) {
        if (m == null) return false;
        if (m.roleId.equals(leaderRole)) return true;
        return permsOf(m.clanId, m.roleId).contains(permission);
    }

    /** Следующая роль выше/ниже среди ролей клана (кроме лидера). */
    public Role next(int clanId, String roleId, boolean up) {
        List<Role> sorted = forClan(clanId);
        sorted.removeIf(r -> r.id().equals(leaderRole));
        sorted.sort(Comparator.comparingInt(Role::priority));
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).id().equals(roleId)) {
                int j = up ? i + 1 : i - 1;
                return j >= 0 && j < sorted.size() ? sorted.get(j) : null;
            }
        }
        return null;
    }

    // ---------- редактирование (только лидер клана) ----------
    private Result guard(Clan c, String roleId) {
        if (roleId.equals(leaderRole)) return Result.fail("roles-leader-locked");
        if (!exists(roleId) || !availableTo(c.id, roleId)) return Result.fail("roles-unknown");
        return Result.ok();
    }

    public Result create(Clan c, String slug, String name, int priority) {
        if (!slug.matches("[a-z0-9]{2,12}")) return Result.fail("roles-bad-id");
        if (!name.matches("[A-Za-zА-Яа-яЁё0-9 _-]{2,16}")) return Result.fail("roles-bad-name");
        if (priority < 1 || priority > 99) return Result.fail("roles-bad-priority");
        int max = plugin.getConfig().getInt("clan.max-custom-roles", 5);
        long mine = custom.keySet().stream().filter(k -> k.startsWith("c" + c.id + "_")).count();
        if (mine >= max) return Result.fail("roles-limit", "max", String.valueOf(max));
        String id = "c" + c.id + "_" + slug;
        if (custom.containsKey(id)) return Result.fail("roles-id-taken");
        Role r = new Role(id, name, "", "&f", priority, new LinkedHashSet<>());
        custom.put(id, r);
        persist(c, r);
        plugin.clans().repo().addHistory(c.id, "ROLE", "Создана роль " + name);
        return Result.ok();
    }

    public Result delete(Clan c, String roleId) {
        Result g = guard(c, roleId);
        if (!g.success()) return g;
        if (isBuiltin(roleId)) return Result.fail("roles-builtin");
        custom.remove(roleId);
        Map<String, Set<String>> ov = overrides.get(c.id);
        if (ov != null) ov.remove(roleId);
        plugin.extra().deleteCustomRole(roleId);
        for (ClanMember m : plugin.clans().membersOf(c)) {
            if (m.roleId.equals(roleId)) {
                m.roleId = defaultRole;
                plugin.clans().repo().saveMember(m);
                plugin.tab().refresh(m.uuid);
            }
        }
        plugin.clans().repo().addHistory(c.id, "ROLE", "Удалена роль " + roleId);
        return Result.ok();
    }

    public Result setPermission(Clan c, String roleId, String perm, boolean enable) {
        Result g = guard(c, roleId);
        if (!g.success()) return g;
        if (!PERMISSIONS.contains(perm)) return Result.fail("roles-perm-unknown", "list", String.join(", ", PERMISSIONS));
        Set<String> cur = new LinkedHashSet<>(permsOf(c.id, roleId));
        if (enable) cur.add(perm); else cur.remove(perm);
        if (custom.containsKey(roleId)) {
            Role old = custom.get(roleId);
            Role nr = new Role(old.id(), old.name(), old.symbol(), old.color(), old.priority(), cur);
            custom.put(roleId, nr);
            persist(c, nr);
        } else {
            overrides.computeIfAbsent(c.id, k -> new ConcurrentHashMap<>()).put(roleId, cur);
            plugin.extra().saveRolePerms(c.id, roleId, String.join(",", cur));
        }
        return Result.ok();
    }

    public Result setProperty(Clan c, String roleId, String prop, String value) {
        Result g = guard(c, roleId);
        if (!g.success()) return g;
        if (isBuiltin(roleId)) return Result.fail("roles-builtin");
        Role old = custom.get(roleId);
        Role nr;
        switch (prop) {
            case "name" -> {
                if (!value.matches("[A-Za-zА-Яа-яЁё0-9 _-]{2,16}")) return Result.fail("roles-bad-name");
                nr = new Role(old.id(), value, old.symbol(), old.color(), old.priority(), old.permissions());
            }
            case "color" -> {
                if (!value.matches("&[0-9a-f]")) return Result.fail("roles-bad-color");
                nr = new Role(old.id(), old.name(), old.symbol(), value, old.priority(), old.permissions());
            }
            case "symbol" -> {
                if (value.length() > 2 || value.contains("&")) return Result.fail("roles-bad-name");
                nr = new Role(old.id(), old.name(), value, old.color(), old.priority(), old.permissions());
            }
            case "priority" -> {
                int pr;
                try { pr = Integer.parseInt(value); } catch (NumberFormatException e) { return Result.fail("roles-bad-priority"); }
                if (pr < 1 || pr > 99) return Result.fail("roles-bad-priority");
                nr = new Role(old.id(), old.name(), old.symbol(), old.color(), pr, old.permissions());
            }
            default -> { return Result.fail("roles-usage"); }
        }
        custom.put(roleId, nr);
        persist(c, nr);
        for (ClanMember m : plugin.clans().membersOf(c)) if (m.roleId.equals(roleId)) plugin.tab().refresh(m.uuid);
        return Result.ok();
    }

    private void persist(Clan c, Role r) {
        plugin.extra().saveCustomRole(new ExtraRepository.RoleRow(r.id(), c.id, r.name(), r.symbol(), r.color(), r.priority(), String.join(",", r.permissions())));
    }

    /** Освобождает данные ролей клана при роспуске. */
    public void onClanDisband(Clan c) {
        custom.keySet().removeIf(k -> k.startsWith("c" + c.id + "_"));
        overrides.remove(c.id);
    }
}
