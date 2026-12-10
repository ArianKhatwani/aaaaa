package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ClanRepository;
import ru.diamondsmp.clans.model.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Ядро: хранение кланов в памяти, создание/роспуск, участники, приглашения. Только главный поток. */
public final class ClanManager {
    private static final Pattern NAME_RE = Pattern.compile("^[A-Za-zА-Яа-яЁё0-9_]+$");
    private static final Pattern TAG_RE = Pattern.compile("^[A-Za-zА-Яа-яЁё0-9]+$");

    private final DiamondClans plugin;
    private final ClanRepository repo;
    private final Map<Integer, Clan> byId = new ConcurrentHashMap<>();
    private final Map<String, Clan> byName = new ConcurrentHashMap<>();
    private final Map<String, Clan> byTag = new ConcurrentHashMap<>();
    private final Map<UUID, ClanMember> members = new ConcurrentHashMap<>();
    private final Map<UUID, Invite> invites = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);

    public ClanManager(DiamondClans plugin, ClanRepository repo, ClanRepository.Snapshot snap) {
        this.plugin = plugin;
        this.repo = repo;
        for (Clan c : snap.clans()) {
            index(c);
            c.upgrades.putAll(snap.upgrades().getOrDefault(c.id, Map.of()));
            nextId.accumulateAndGet(c.id + 1, Math::max);
        }
        for (ClanMember m : snap.members()) {
            if (byId.containsKey(m.clanId)) members.put(m.uuid, m);
        }
    }

    public ClanRepository repo() { return repo; }

    private void index(Clan c) {
        byId.put(c.id, c);
        byName.put(c.name.toLowerCase(), c);
        byTag.put(c.tag.toLowerCase(), c);
    }

    private void unindex(Clan c) {
        byId.remove(c.id);
        byName.remove(c.name.toLowerCase());
        byTag.remove(c.tag.toLowerCase());
    }

    // ---------- запросы ----------
    public Clan getClan(int id) { return byId.get(id); }
    public Clan getClanByName(String n) { return n == null ? null : byName.get(n.toLowerCase()); }
    public Clan getClanByTag(String t) { return t == null ? null : byTag.get(t.toLowerCase()); }
    public Clan findClan(String s) {
        Clan c = getClanByName(s);
        return c != null ? c : getClanByTag(s);
    }
    public ClanMember getMember(UUID u) { return members.get(u); }
    public Clan getClanOf(UUID u) {
        ClanMember m = members.get(u);
        return m == null ? null : byId.get(m.clanId);
    }
    public Collection<Clan> allClans() { return byId.values(); }

    public List<ClanMember> membersOf(Clan c) {
        return members.values().stream().filter(m -> m.clanId == c.id)
                .sorted(Comparator.comparingInt((ClanMember m) -> -plugin.roles().get(m.roleId).priority())
                        .thenComparing(m -> m.name.toLowerCase()))
                .collect(Collectors.toList());
    }

    public ClanMember findMemberByName(Clan c, String name) {
        for (ClanMember m : members.values()) {
            if (m.clanId == c.id && m.name.equalsIgnoreCase(name)) return m;
        }
        return null;
    }

    public String leaderName(Clan c) {
        ClanMember m = members.get(c.leader);
        return m != null ? m.name : "?";
    }

    public boolean hasPermission(UUID u, String perm) {
        ClanMember m = members.get(u);
        return m != null && plugin.roles().has(m, perm);
    }

    public List<Clan> topByLevel(int limit) {
        return byId.values().stream()
                .sorted(Comparator.comparingInt((Clan c) -> -c.level).thenComparingLong(c -> -c.totalExp))
                .limit(limit).collect(Collectors.toList());
    }

    // ---------- валидация ----------
    public Result validateName(String name) {
        int min = plugin.getConfig().getInt("clan.name-min", 3), max = plugin.getConfig().getInt("clan.name-max", 16);
        if (name.length() < min || name.length() > max || !NAME_RE.matcher(name).matches())
            return Result.fail("invalid-name", "min", String.valueOf(min), "max", String.valueOf(max));
        if (getClanByName(name) != null) return Result.fail("name-taken");
        return Result.ok();
    }

    public Result validateTag(String tag) {
        int min = plugin.getConfig().getInt("clan.tag-min", 2), max = plugin.getConfig().getInt("clan.tag-max", 5);
        if (tag.length() < min || tag.length() > max || !TAG_RE.matcher(tag).matches())
            return Result.fail("invalid-tag", "min", String.valueOf(min), "max", String.valueOf(max));
        if (getClanByTag(tag) != null) return Result.fail("tag-taken");
        return Result.ok();
    }

    // ---------- создание / роспуск ----------
    public Result create(Player p, String name, String tag, boolean charge) {
        if (members.containsKey(p.getUniqueId())) return Result.fail("already-in-clan");
        Result r = validateName(name);
        if (!r.success()) return r;
        r = validateTag(tag);
        if (!r.success()) return r;
        long cost = Math.max(0, plugin.getConfig().getLong("clan.create-cost", 0));
        if (charge && cost > 0 && !plugin.economy().withdraw(p.getUniqueId(), cost)) {
            return Result.fail("not-enough-money", "cost", String.valueOf(cost),
                    "currency", plugin.getConfig().getString("economy.currency-name", ""));
        }
        createInternal(name, tag, p.getUniqueId(), p.getName());
        return Result.ok();
    }

    public Clan createInternal(String name, String tag, UUID leader, String leaderName) {
        long now = System.currentTimeMillis();
        Clan c = new Clan(nextId.getAndIncrement(), name, tag,
                plugin.getConfig().getString("clan.default-color", "&b"), leader, now);
        index(c);
        ClanMember m = new ClanMember(leader, leaderName, c.id, plugin.roles().leaderRoleId(), now);
        members.put(leader, m);
        repo.saveClan(c);
        repo.saveMember(m);
        repo.addHistory(c.id, "CREATE", "Клан создан лидером " + leaderName);
        refreshTab(c);
        plugin.quests().ensure(c);
        plugin.achievements().inc(c, "created", 1);
        plugin.achievements().inc(c, "total_joins", 1);
        return c;
    }

    public void disband(Clan c) {
        if (plugin.market().clanHasOffers(c.id)) return;
        plugin.wars().onClanDisband(c);
        plugin.roles().onClanDisband(c);
        plugin.market().onClanDisband(c);
        plugin.newYear().onClanDisband(c);
        plugin.territories().onClanDisband(c);
        plugin.diplomacy().onClanDisband(c);
        plugin.extra().deleteClanData(c.id);
        List<ClanMember> list = membersOf(c);
        for (ClanMember m : list) members.remove(m.uuid);
        unindex(c);
        invites.values().removeIf(i -> i.clanId() == c.id);
        repo.deleteClan(c.id);
        for (ClanMember m : list) plugin.tab().refresh(m.uuid);
    }

    // ---------- участники ----------
    public Result join(Clan c, UUID uuid, String name) {
        if (members.containsKey(uuid)) return Result.fail("player-already-in-clan", "name", name);
        int max = plugin.levels().memberLimit(c);
        if (membersOf(c).size() >= max) return Result.fail("clan-full", "max", String.valueOf(max));
        ClanMember m = new ClanMember(uuid, name, c.id, plugin.roles().defaultRoleId(), System.currentTimeMillis());
        members.put(uuid, m);
        repo.saveMember(m);
        repo.addHistory(c.id, "JOIN", name + " вступил в клан");
        plugin.achievements().inc(c, "total_joins", 1);
        plugin.tab().refresh(uuid);
        return Result.ok();
    }

    public void removeMember(UUID uuid, String historyText) {
        if (plugin.market().hasOffers(uuid)) return; // предметы на рынке не должны пропасть
        ClanMember m = members.remove(uuid);
        if (m == null) return;
        repo.deleteMember(uuid);
        repo.addHistory(m.clanId, "LEAVE", historyText.replace("{player}", m.name));
        plugin.tab().refresh(uuid);
    }

    public void setLeader(Clan c, UUID newLeader) {
        ClanMember nm = members.get(newLeader);
        if (nm == null || nm.clanId != c.id) return;
        ClanMember old = members.get(c.leader);
        if (old != null && old != nm) {
            old.roleId = plugin.roles().exists("deputy") ? "deputy" : plugin.roles().defaultRoleId();
            repo.saveMember(old);
        }
        nm.roleId = plugin.roles().leaderRoleId();
        c.leader = newLeader;
        repo.saveMember(nm);
        repo.saveClan(c);
        repo.addHistory(c.id, "LEADER", "Новый лидер: " + nm.name);
        refreshTab(c);
    }

    public Result setRole(Clan c, ClanMember target, String roleId) {
        if (!plugin.roles().availableTo(c.id, roleId)) return Result.fail("role-invalid",
                "roles", plugin.roles().forClan(c.id).stream().map(Role::id).collect(Collectors.joining(", ")));
        target.roleId = roleId;
        repo.saveMember(target);
        repo.addHistory(c.id, "ROLE", target.name + " теперь " + plugin.roles().get(roleId).name());
        plugin.tab().refresh(target.uuid);
        return Result.ok();
    }

    /** Переименование клана/тега: обновляет индексы и TAB. */
    public Result rename(Clan c, String newName) {
        if (!newName.equalsIgnoreCase(c.name)) {
            Result r = validateName(newName);
            if (!r.success()) return r;
        }
        long last = Long.parseLong(c.meta.getOrDefault("renamed_at", "0"));
        long cd = plugin.getConfig().getLong("clan.rename-cooldown-hours", 72) * 3_600_000L;
        if (System.currentTimeMillis() - last < cd)
            return Result.fail("rename-cooldown", "hours", String.valueOf((cd - (System.currentTimeMillis() - last)) / 3_600_000L + 1));
        String old = c.name;
        byName.remove(c.name.toLowerCase());
        c.name = newName;
        byName.put(newName.toLowerCase(), c);
        stampRename(c);
        repo.saveClan(c);
        repo.addHistory(c.id, "RENAME", "Смена названия: " + old + " → " + newName);
        refreshTab(c);
        return Result.ok();
    }

    public Result retag(Clan c, String newTag) {
        Result r = validateTag(newTag);
        if (!r.success()) return r;
        long last = Long.parseLong(c.meta.getOrDefault("renamed_at", "0"));
        long cd = plugin.getConfig().getLong("clan.rename-cooldown-hours", 72) * 3_600_000L;
        if (System.currentTimeMillis() - last < cd)
            return Result.fail("rename-cooldown", "hours", String.valueOf((cd - (System.currentTimeMillis() - last)) / 3_600_000L + 1));
        String old = c.tag;
        byTag.remove(c.tag.toLowerCase());
        c.tag = newTag;
        byTag.put(newTag.toLowerCase(), c);
        stampRename(c);
        repo.saveClan(c);
        repo.addHistory(c.id, "RENAME", "Смена тега: " + old + " → " + newTag);
        refreshTab(c);
        return Result.ok();
    }

    private void stampRename(Clan c) {
        c.meta.put("renamed_at", String.valueOf(System.currentTimeMillis()));
        plugin.extra().saveMeta(c.id, "renamed_at", c.meta.get("renamed_at"));
    }

    public void setColor(Clan c, String color) {
        c.color = color;
        repo.saveClan(c);
        refreshTab(c);
    }

    public void setDescription(Clan c, String d) {
        c.description = d;
        repo.saveClan(c);
    }

    public void refreshTab(Clan c) {
        for (ClanMember m : membersOf(c)) plugin.tab().refresh(m.uuid);
    }

    // ---------- приглашения ----------
    public Result invite(Player inviter, Player target) {
        ClanMember im = members.get(inviter.getUniqueId());
        if (im == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(im, "invite")) return Result.fail("no-permission");
        if (members.containsKey(target.getUniqueId())) return Result.fail("player-already-in-clan", "name", target.getName());
        Clan c = byId.get(im.clanId);
        int max = plugin.levels().memberLimit(c);
        if (membersOf(c).size() >= max) return Result.fail("clan-full", "max", String.valueOf(max));
        long ttl = plugin.getConfig().getLong("clan.invite-expire-seconds", 60);
        invites.put(target.getUniqueId(), new Invite(c.id, inviter.getUniqueId(), System.currentTimeMillis() + ttl * 1000));
        plugin.messages().send(target, "invite-received", "inviter", inviter.getName(), "name", c.name,
                "tag", c.color + c.tag, "seconds", String.valueOf(ttl));
        return Result.ok();
    }

    /** Приглашения хранятся только на сервере и проверяются повторно при принятии. */
    public Result accept(Player p) {
        Invite inv = invites.remove(p.getUniqueId());
        if (inv == null) return Result.fail("no-invite");
        if (inv.expiresAt() < System.currentTimeMillis()) return Result.fail("invite-expired");
        Clan c = byId.get(inv.clanId());
        if (c == null) return Result.fail("invite-expired");
        Result r = join(c, p.getUniqueId(), p.getName());
        if (!r.success()) return r;
        plugin.messages().send(p, "joined", "name", c.name);
        for (ClanMember m : membersOf(c)) {
            Player o = Bukkit.getPlayer(m.uuid);
            if (o != null && o != p) plugin.messages().send(o, "member-joined", "player", p.getName());
        }
        return Result.ok();
    }

    public Result deny(Player p) {
        Invite inv = invites.remove(p.getUniqueId());
        if (inv == null) return Result.fail("no-invite");
        Player inviter = Bukkit.getPlayer(inv.inviter());
        if (inviter != null) plugin.messages().send(inviter, "invite-denied-notify", "player", p.getName());
        return Result.ok();
    }

    public void clearInvite(UUID u) { invites.remove(u); }

    public boolean hasInvite(UUID u) {
        Invite i = invites.get(u);
        return i != null && i.expiresAt() >= System.currentTimeMillis();
    }

    public void shutdown() {
        // Данные уже ставятся в очередь записи при каждом изменении; Database.close() дожидается очереди.
        for (Clan c : byId.values()) repo.saveClan(c);
    }
}
