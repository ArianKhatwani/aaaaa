package ru.diamondsmp.clans.command;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.*;

import java.util.*;
import java.util.stream.Collectors;

public final class ClanCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBS = List.of("create", "disband", "invite", "accept", "deny", "leave", "kick",
            "info", "list", "top", "menu", "transfer", "role", "color", "desc", "bank", "deposit", "withdraw", "upgrades", "quests", "achievements", "history", "ally", "enemy", "neutral", "relations", "war", "wars", "surrender", "territories", "rename", "tag", "title", "market", "banner", "emblem", "effect", "decor", "cosmetics", "dues", "goal", "event", "roles", "enterprise", "newyear", "hat", "advent", "help");
    private final DiamondClans plugin;

    public ClanCommand(DiamondClans plugin) { this.plugin = plugin; }

    /** Сумма: целое число, допускаются суффиксы k (тыс.) и m (млн). Возвращает -1 при ошибке. */
    private long parseAmount(String s) {
        try {
            String t = s.toLowerCase().replace("_", "");
            long mult = 1;
            if (t.endsWith("k")) { mult = 1_000L; t = t.substring(0, t.length() - 1); }
            else if (t.endsWith("m")) { mult = 1_000_000L; t = t.substring(0, t.length() - 1); }
            return Math.multiplyExact(Long.parseLong(t), mult);
        } catch (Exception e) {
            return -1;
        }
    }

    private static String bar(long cur, long max) {
        int f = (int) Math.round(Math.min(1.0, max <= 0 ? 1 : (double) cur / max) * 15);
        StringBuilder sb = new StringBuilder("&a");
        for (int i = 0; i < 15; i++) { if (i == f) sb.append("&7"); sb.append("█"); }
        return sb.toString();
    }

    private void fail(Player p, Result r) { plugin.messages().send(p, r.key(), r.args()); }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) { plugin.messages().send(s, "players-only"); return true; }
        if (a.length == 0) { sub(p, "menu", a); return true; }
        sub(p, a[0].toLowerCase(), a);
        return true;
    }

    private void sub(Player p, String sub, String[] a) {
        var cm = plugin.clans();
        var msg = plugin.messages();
        ClanMember me = cm.getMember(p.getUniqueId());
        Clan clan = me == null ? null : cm.getClan(me.clanId);
        switch (sub) {
            case "help" -> {
                p.sendMessage(Messages.color("&b/clan &7create <название> <тег> | disband | invite <игрок> | accept | deny | leave | kick <игрок>"));
                p.sendMessage(Messages.color("&b/clan &7info [клан] | list | top | menu | transfer <игрок> | role <игрок> <роль> | color <код> | desc <текст>"));
            }
            case "create" -> {
                if (a.length < 3) { msg.send(p, "admin-usage", "usage", "/clan create <название> <тег>"); return; }
                Result r = cm.create(p, a[1], a[2], true);
                if (!r.success()) { fail(p, r); return; }
                Clan c = cm.getClanByName(a[1]);
                msg.send(p, "created", "name", c.name, "tag", c.color + c.tag);
                Bukkit.broadcast(msg.component("created-broadcast", "player", p.getName(), "name", c.name, "tag", c.color + c.tag));
            }
            case "disband" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!clan.leader.equals(p.getUniqueId())) { msg.send(p, "leader-only"); return; }
                if (a.length < 2 || !a[1].equalsIgnoreCase("confirm")) { msg.send(p, "disband-confirm"); return; }
                if (plugin.market().clanHasOffers(clan.id)) { msg.send(p, "market-has-offers"); return; }
                List<ClanMember> list = cm.membersOf(clan);
                cm.disband(clan);
                for (ClanMember m : list) {
                    Player o = Bukkit.getPlayer(m.uuid);
                    if (o != null) msg.send(o, "disbanded", "name", clan.name);
                }
            }
            case "invite" -> {
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan invite <игрок>"); return; }
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null) { msg.send(p, "player-not-found", "name", a[1]); return; }
                if (t.equals(p)) { msg.send(p, "cannot-self"); return; }
                Result r = cm.invite(p, t);
                if (!r.success()) fail(p, r); else msg.send(p, "invite-sent", "player", t.getName());
            }
            case "accept" -> {
                if (cm.hasInvite(p.getUniqueId())) { Result r = cm.accept(p); if (!r.success()) fail(p, r); }
                else { Result r = plugin.wars().accept(p); if (!r.success()) fail(p, r); }
            }
            case "deny" -> {
                if (cm.hasInvite(p.getUniqueId())) { Result r = cm.deny(p); if (!r.success()) fail(p, r); else msg.send(p, "invite-denied"); }
                else { Result r = plugin.wars().deny(p); if (!r.success()) fail(p, r); }
            }
            case "leave" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (clan.leader.equals(p.getUniqueId())) { msg.send(p, "leader-cannot-leave"); return; }
                if (plugin.market().hasOffers(p.getUniqueId())) { msg.send(p, "market-has-offers"); return; }
                cm.removeMember(p.getUniqueId(), "{player} покинул клан");
                msg.send(p, "left", "name", clan.name);
                for (ClanMember m : cm.membersOf(clan)) {
                    Player o = Bukkit.getPlayer(m.uuid);
                    if (o != null) msg.send(o, "member-left", "player", p.getName());
                }
            }
            case "kick" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "kick")) { msg.send(p, "no-permission"); return; }
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan kick <игрок>"); return; }
                ClanMember t = cm.findMemberByName(clan, a[1]);
                if (t == null) { msg.send(p, "player-not-in-your-clan", "name", a[1]); return; }
                if (t.uuid.equals(p.getUniqueId())) { msg.send(p, "cannot-self"); return; }
                if (plugin.market().hasOffers(t.uuid)) { msg.send(p, "market-has-offers"); return; }
                if (t.uuid.equals(clan.leader) || plugin.roles().get(me.roleId).priority() <= plugin.roles().get(t.roleId).priority()) {
                    msg.send(p, "cannot-target"); return;
                }
                cm.removeMember(t.uuid, "{player} исключён игроком " + p.getName());
                Player o = Bukkit.getPlayer(t.uuid);
                if (o != null) msg.send(o, "kicked", "name", clan.name);
                msg.send(p, "kick-done", "player", t.name);
            }
            case "transfer" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!clan.leader.equals(p.getUniqueId())) { msg.send(p, "leader-only"); return; }
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan transfer <игрок>"); return; }
                ClanMember t = cm.findMemberByName(clan, a[1]);
                if (t == null) { msg.send(p, "player-not-in-your-clan", "name", a[1]); return; }
                if (t.uuid.equals(p.getUniqueId())) { msg.send(p, "cannot-self"); return; }
                cm.setLeader(clan, t.uuid);
                for (ClanMember m : cm.membersOf(clan)) {
                    Player o = Bukkit.getPlayer(m.uuid);
                    if (o != null) msg.send(o, "transfer-done", "player", t.name);
                }
            }
            case "role" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "manage_roles")) { msg.send(p, "no-permission"); return; }
                if (a.length < 3) { msg.send(p, "admin-usage", "usage", "/clan role <игрок> <роль>"); return; }
                ClanMember t = cm.findMemberByName(clan, a[1]);
                if (t == null) { msg.send(p, "player-not-in-your-clan", "name", a[1]); return; }
                String roleId = a[2].toLowerCase();
                if (roleId.equals(plugin.roles().leaderRoleId())) { msg.send(p, "role-leader"); return; }
                if (!plugin.roles().availableTo(clan.id, roleId)) {
                    msg.send(p, "role-invalid", "roles", plugin.roles().forClan(clan.id).stream().map(Role::id).collect(Collectors.joining(", ")));
                    return;
                }
                int myPrio = plugin.roles().get(me.roleId).priority();
                if (t.uuid.equals(clan.leader) || t.uuid.equals(p.getUniqueId())
                        || plugin.roles().get(t.roleId).priority() >= myPrio
                        || plugin.roles().get(roleId).priority() >= myPrio) { msg.send(p, "cannot-target"); return; }
                Result r = cm.setRole(clan, t, roleId);
                if (!r.success()) { fail(p, r); return; }
                Role nr = plugin.roles().get(roleId);
                msg.send(p, "role-set", "player", t.name, "role", nr.color() + nr.name());
            }
            case "color" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "manage_cosmetics")) { msg.send(p, "no-permission"); return; }
                List<String> allowed = plugin.getConfig().getStringList("clan.allowed-colors");
                if (a.length < 2 || !allowed.contains(a[1])) {
                    msg.send(p, "color-invalid", "colors", String.join(" ", allowed)); return;
                }
                cm.setColor(clan, a[1]);
                msg.send(p, "color-set", "color", a[1], "tag", clan.tag);
            }
            case "desc" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "edit_description")) { msg.send(p, "no-permission"); return; }
                String d = String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim();
                int max = plugin.getConfig().getInt("clan.description-max", 64);
                if (d.length() > max) { msg.send(p, "desc-too-long", "max", String.valueOf(max)); return; }
                cm.setDescription(clan, d.replace("&", ""));
                msg.send(p, "desc-set");
            }
            case "info" -> {
                Clan c = a.length >= 2 ? cm.findClan(a[1]) : clan;
                if (c == null) {
                    if (a.length >= 2) msg.send(p, "clan-not-found", "name", a[1]); else msg.send(p, "not-in-clan");
                    return;
                }
                p.sendMessage(msg.component("info-header", "name", c.name, "tag", c.color + c.tag));
                boolean max = c.level >= plugin.levels().maxLevel();
                String[] lines = {
                        "&7Лидер: &f" + cm.leaderName(c),
                        "&7Уровень: &f" + c.level + " " + plugin.levels().progressBar(c, 16),
                        "&7Опыт: &f" + c.exp + (max ? "" : "/" + plugin.levels().requiredExp(c.level)) + " &7(всего &f" + c.totalExp + "&7)",
                        "&7Участники: &f" + cm.membersOf(c).size() + "/" + plugin.levels().memberLimit(c),
                        "&7Победы: &a" + c.wins + " &7Поражения: &c" + c.losses + " &7Убийства: &f" + c.kills,
                        "&7Казна: &6" + c.balance + " &7Территорий: &f" + plugin.territories().countOwned(c.id) + " &7Рейтинг: &f#" + plugin.placeholders().rankOf(c),
                        "&7Описание: &f" + (c.description.isEmpty() ? "—" : c.description)};
                for (String l : lines) p.sendMessage(Messages.color(l));
            }
            case "list" -> {
                List<Clan> all = new ArrayList<>(cm.allClans());
                all.sort(Comparator.comparingInt((Clan c) -> -c.level));
                p.sendMessage(Messages.color("&bКланы сервера &7(" + all.size() + "):"));
                for (int i = 0; i < Math.min(20, all.size()); i++) {
                    Clan c = all.get(i);
                    p.sendMessage(Messages.color("&8- &f" + c.name + " &8[" + c.color + c.tag + "&8] &7ур. " + c.level
                            + ", участников: " + cm.membersOf(c).size()));
                }
            }
            case "top" -> {
                var cat = plugin.rankings().category(a.length > 1 ? a[1] : "level");
                if (cat == null) {
                    p.sendMessage(Messages.color("&cКатегории: &f" + plugin.rankings().categories().stream().map(x -> x.id()).collect(Collectors.joining(", "))));
                    return;
                }
                p.sendMessage(Messages.color("&6ТОП-10 кланов &7— " + cat.name() + ":"));
                int i = 1;
                for (var en : plugin.rankings().top(cat.id(), 10)) {
                    p.sendMessage(Messages.color("&e#" + i++ + " &f" + en.clan().name + " &8[" + en.clan().color + en.clan().tag + "&8] &7" + plugin.rankings().display(cat.id(), en)));
                }
                if (a.length == 1) plugin.gui().extra().openRankings(p, "level");
            }
            case "deposit", "withdraw" -> {
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan " + sub + " <сумма>"); return; }
                long amount = parseAmount(a[1]);
                if (amount <= 0) { msg.send(p, "invalid-number"); return; }
                Result r = sub.equals("deposit") ? plugin.bank().deposit(p, amount) : plugin.bank().withdraw(p, amount);
                if (!r.success()) fail(p, r);
            }
            case "bank" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                String mode = a.length > 1 ? a[1].toLowerCase() : "";
                if (mode.equals("top")) {
                    msg.send(p, "bank-top-header");
                    int i = 1;
                    for (Clan c : plugin.bank().topByBalance(10)) {
                        p.sendMessage(msg.component("bank-top-line", "pos", String.valueOf(i++), "name", c.name,
                                "tag", c.color + c.tag, "balance", String.valueOf(c.balance)));
                    }
                } else if (mode.equals("history")) {
                    final Clan target = clan;
                    plugin.bank().loadHistory(target, list -> {
                        if (!p.isOnline()) return;
                        msg.send(p, "bank-history-header");
                        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("dd.MM HH:mm");
                        for (Tx t : list) {
                            p.sendMessage(msg.component("bank-history-line", "date", df.format(new Date(t.ts())), "player", t.player(),
                                    "type", t.type().equals("DEPOSIT") ? "внёс" : "снял", "amount", String.valueOf(t.amount()),
                                    "balance", String.valueOf(t.balanceAfter())));
                        }
                    });
                } else {
                    msg.send(p, "bank-info", "balance", String.valueOf(clan.balance), "currency", plugin.bank().currency(),
                            "capacity", String.valueOf(plugin.bank().capacity(clan)));
                }
            }
            case "upgrades" -> plugin.gui().openUpgrades(p, null);
            case "quests" -> plugin.gui().extra().openQuests(p);
            case "achievements" -> plugin.gui().extra().openAchievements(p);
            case "history" -> plugin.gui().extra().openHistory(p, 0);
            case "territories" -> plugin.gui().extra().openTerritories(p);
            case "wars" -> plugin.gui().extra().openWars(p);
            case "relations" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                plugin.gui().extra().openDiplomacy(p);
                msg.send(p, "diplo-header");
                for (Clan o : plugin.diplomacy().related(clan, ru.diamondsmp.clans.manager.ClanDiplomacyManager.Relation.ALLY))
                    p.sendMessage(Messages.color("&a  союзник: &f" + o.name + " &7(онлайн: " + plugin.diplomacy().onlineCount(o) + ")"));
                for (Clan o : plugin.diplomacy().related(clan, ru.diamondsmp.clans.manager.ClanDiplomacyManager.Relation.ENEMY))
                    p.sendMessage(Messages.color("&c  враг: &f" + o.name));
            }
            case "ally" -> {
                if (a.length >= 2 && a[1].equalsIgnoreCase("accept")) { Result r = plugin.diplomacy().acceptAlly(p); if (!r.success()) fail(p, r); return; }
                if (a.length >= 2 && a[1].equalsIgnoreCase("deny")) { Result r = plugin.diplomacy().denyAlly(p); if (!r.success()) fail(p, r); return; }
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan ally <клан|accept|deny>"); return; }
                Clan t = cm.findClan(a[1]);
                if (t == null) { msg.send(p, "clan-not-found", "name", a[1]); return; }
                Result r = plugin.diplomacy().requestAlly(p, t);
                if (!r.success()) fail(p, r);
            }
            case "enemy", "neutral" -> {
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan " + sub + " <клан>"); return; }
                Clan t = cm.findClan(a[1]);
                if (t == null) { msg.send(p, "clan-not-found", "name", a[1]); return; }
                Result r = sub.equals("enemy") ? plugin.diplomacy().setEnemy(p, t) : plugin.diplomacy().setNeutral(p, t);
                if (!r.success()) fail(p, r);
            }
            case "war" -> {
                if (a.length >= 2 && a[1].equalsIgnoreCase("info")) {
                    if (clan == null) { msg.send(p, "not-in-clan"); return; }
                    var w = plugin.wars().warOf(clan.id);
                    if (w == null) { msg.send(p, "war-not-in"); return; }
                    p.sendMessage(msg.component("war-info-line", "a", w.nameA, "b", w.nameB, "sa", String.valueOf(w.scoreA), "sb", String.valueOf(w.scoreB),
                            "state", w.state.equals("PREP") ? "подготовка" : "бой", "left", plugin.wars().timeLeft(w), "format", w.format));
                    return;
                }
                if (a.length >= 3 && a[1].equalsIgnoreCase("join")) {
                    Result jr = plugin.wars().join(p, a[2]);
                    if (!jr.success()) fail(p, jr);
                    return;
                }
                if (a.length < 2) { msg.send(p, "war-usage"); return; }
                Result r = plugin.wars().declare(p, a[1], a.length > 2 ? a[2] : null, a.length > 3 ? a[3] : null);
                if (!r.success()) fail(p, r);
            }
            case "surrender" -> { Result r = plugin.wars().surrender(p); if (!r.success()) fail(p, r); }
            case "rename", "tag" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!clan.leader.equals(p.getUniqueId())) { msg.send(p, "leader-only"); return; }
                if (a.length < 2) { msg.send(p, "admin-usage", "usage", "/clan " + sub + " <значение>"); return; }
                long cost = Math.max(0, plugin.getConfig().getLong("clan.rename-cost", 0));
                // сначала проверки без списания, затем списание и применение
                Result chk = sub.equals("rename") ? cm.validateName(a[1]) : cm.validateTag(a[1]);
                if (!chk.success()) { fail(p, chk); return; }
                if (cost > 0 && !plugin.economy().withdraw(p.getUniqueId(), cost)) {
                    msg.send(p, "not-enough-money", "cost", String.valueOf(cost), "currency", plugin.getConfig().getString("economy.currency-name", ""));
                    return;
                }
                Result r = sub.equals("rename") ? cm.rename(clan, a[1]) : cm.retag(clan, a[1]);
                if (!r.success()) { if (cost > 0) plugin.economy().deposit(p.getUniqueId(), cost); fail(p, r); return; }
                if (sub.equals("rename")) msg.send(p, "rename-done", "name", clan.name); else msg.send(p, "tag-done", "tag", clan.color + clan.tag);
            }
            case "market" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                String mode = a.length > 1 ? a[1].toLowerCase() : "";
                if (mode.equals("order")) {
                    if (a.length < 5) { msg.send(p, "admin-usage", "usage", "/clan market order <материал> <кол-во> <цена за шт>"); return; }
                    org.bukkit.Material om = org.bukkit.Material.matchMaterial(a[2]);
                    Result r = plugin.market().createOrder(p, om, parseAmount(a[3]), parseAmount(a[4]));
                    if (!r.success()) fail(p, r);
                } else if (mode.equals("orders")) {
                    msg.send(p, "order-list-header");
                    for (var o : plugin.market().ordersOf(clan.id))
                        p.sendMessage(msg.component("order-list-line", "id", String.valueOf(o.id()), "item", o.material().name(), "left", String.valueOf(o.remaining()), "unit", String.valueOf(o.unit())));
                } else if (mode.equals("fill") || mode.equals("cancelorder")) {
                    if (a.length < 3) { msg.send(p, "admin-usage", "usage", "/clan market " + mode + " <id>" + (mode.equals("fill") ? " [кол-во]" : "")); return; }
                    int oid;
                    try { oid = Integer.parseInt(a[2]); } catch (NumberFormatException e) { msg.send(p, "invalid-number"); return; }
                    Result r = mode.equals("fill") ? plugin.market().fillOrder(p, oid, a.length > 3 ? (int) Math.min(Integer.MAX_VALUE, parseAmount(a[3])) : 0) : plugin.market().cancelOrder(p, oid);
                    if (!r.success()) fail(p, r);
                } else if (mode.equals("sell")) {
                    long price = a.length > 2 ? parseAmount(a[2]) : -1;
                    if (price <= 0) { msg.send(p, "admin-usage", "usage", "/clan market sell <цена>"); return; }
                    Result r = plugin.market().sell(p, price);
                    if (!r.success()) fail(p, r);
                } else if (mode.equals("history")) {
                    plugin.extra().loadMarketHistory(clan.id, plugin.getConfig().getInt("market.history-size", 10), list -> {
                        if (!p.isOnline()) return;
                        msg.send(p, "market-history-header");
                        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("dd.MM HH:mm");
                        for (var t : list) p.sendMessage(msg.component("market-history-line", "date", df.format(new Date(t.ts())),
                                "buyer", t.buyer(), "seller", t.seller(), "item", t.item(), "price", String.valueOf(t.price())));
                    }, r -> Bukkit.getScheduler().runTask(plugin, r));
                } else plugin.gui().extra().openMarket(p, 0);
            }
            case "cosmetics" -> plugin.gui().extra().openCosmetics(p);
            case "hat", "hats" -> {
                if (a.length < 2) { plugin.gui().extra().openHats(p); return; }
                if (a[1].equalsIgnoreCase("off")) { plugin.hats().unequip(p, true); msg.send(p, "hat-removed"); return; }
                Result r = plugin.hats().equip(p, a[1].toLowerCase());
                if (!r.success()) fail(p, r);
            }
            case "advent" -> {
                if (!plugin.advent().commandAllowed()) { msg.send(p, "advent-closed"); return; }
                plugin.gui().extra().openAdvent(p);
            }
            case "newyear" -> {
                var ny = plugin.newYear();
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                switch (op) {
                    case "place" -> {
                        if (a.length < 3) { msg.send(p, "ny-bad-type"); return; }
                        Result r = ny.place(p, a[2].toLowerCase());
                        if (!r.success()) fail(p, r);
                    }
                    case "remove" -> { Result r = ny.removeNearest(p); if (!r.success()) fail(p, r); }
                    case "effect" -> {
                        if (a.length < 3) { msg.send(p, "ny-effect-unknown"); return; }
                        Result r = ny.setEffect(p, a[2].toLowerCase());
                        if (!r.success()) fail(p, r);
                    }
                    default -> { if (!ny.isOpen()) msg.send(p, "ny-closed"); plugin.gui().extra().openNewYear(p); }
                }
            }
            case "enterprise" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (a.length >= 3 && a[1].equalsIgnoreCase("upgrade")) {
                    Result r = plugin.enterprises().upgrade(p, a[2].toLowerCase());
                    if (!r.success()) fail(p, r);
                } else plugin.gui().extra().openEnterprises(p);
            }
            case "roles" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                var rm = plugin.roles();
                if (op.isEmpty()) { plugin.gui().extra().openRoles(p); return; }
                if (op.equals("list")) {
                    msg.send(p, "roles-header");
                    for (Role r : rm.forClan(clan.id)) {
                        p.sendMessage(msg.component("roles-line", "color", r.color(), "name", r.name(), "id", r.id(),
                                "priority", String.valueOf(r.priority()), "perms", String.join(", ", rm.permsOf(clan.id, r.id()))));
                    }
                    return;
                }
                if (!clan.leader.equals(p.getUniqueId())) { msg.send(p, "leader-only"); return; }
                switch (op) {
                    case "create" -> {
                        if (a.length < 5) { msg.send(p, "admin-usage", "usage", "/clan roles create <id> <приоритет 1-99> <название>"); return; }
                        int pr;
                        try { pr = Integer.parseInt(a[3]); } catch (NumberFormatException e) { msg.send(p, "roles-bad-priority"); return; }
                        String name = String.join(" ", Arrays.copyOfRange(a, 4, a.length));
                        Result r = rm.create(clan, a[2].toLowerCase(), name, pr);
                        if (!r.success()) fail(p, r); else msg.send(p, "roles-created", "name", name, "id", "c" + clan.id + "_" + a[2].toLowerCase());
                    }
                    case "delete" -> {
                        if (a.length < 3) { msg.send(p, "roles-usage"); return; }
                        Result r = rm.delete(clan, a[2]);
                        if (!r.success()) fail(p, r); else msg.send(p, "roles-deleted", "id", a[2]);
                    }
                    case "perm" -> {
                        if (a.length < 5) { msg.send(p, "admin-usage", "usage", "/clan roles perm <роль> <право> <add|remove>"); return; }
                        boolean enable = a[4].equalsIgnoreCase("add");
                        if (!enable && !a[4].equalsIgnoreCase("remove")) { msg.send(p, "roles-usage"); return; }
                        Result r = rm.setPermission(clan, a[2], a[3].toLowerCase(), enable);
                        if (!r.success()) fail(p, r);
                        else msg.send(p, "roles-perm-changed", "perm", a[3].toLowerCase(), "id", a[2], "state", enable ? "&aвключено" : "&cвыключено");
                    }
                    case "set" -> {
                        if (a.length < 5) { msg.send(p, "admin-usage", "usage", "/clan roles set <роль> <name|color|symbol|priority> <значение>"); return; }
                        String val = String.join(" ", Arrays.copyOfRange(a, 4, a.length));
                        Result r = rm.setProperty(clan, a[2], a[3].toLowerCase(), val);
                        if (!r.success()) fail(p, r); else msg.send(p, "roles-prop-set", "id", a[2]);
                    }
                    default -> msg.send(p, "roles-usage");
                }
            }
            case "event" -> {
                if (!plugin.events().isActive()) msg.send(p, "event-none");
                else msg.send(p, "event-active", "type", plugin.events().activeType(), "left", plugin.events().timeLeft());
            }
            case "banner" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (a.length > 1 && a[1].equalsIgnoreCase("set")) {
                    if (!plugin.roles().has(me, "manage_cosmetics")) { msg.send(p, "no-permission"); return; }
                    Result r = plugin.cosmetics().saveBanner(p, clan);
                    if (!r.success()) fail(p, r); else msg.send(p, "cosmetic-banner-saved");
                } else {
                    Result r = plugin.cosmetics().giveBanner(p, clan);
                    if (!r.success()) fail(p, r); else msg.send(p, "cosmetic-banner-given");
                }
            }
            case "emblem", "effect" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "manage_cosmetics")) { msg.send(p, "no-permission"); return; }
                if (a.length < 2) { plugin.gui().extra().openCosmetics(p); return; }
                Result r = sub.equals("emblem") ? plugin.cosmetics().setEmblem(clan, a[1]) : plugin.cosmetics().setEffect(clan, a[1]);
                if (!r.success()) { fail(p, r); return; }
                if (sub.equals("emblem")) msg.send(p, "cosmetic-emblem-set", "name", plugin.cosmetics().emblemById(a[1].toLowerCase()).name());
                else msg.send(p, "cosmetic-effect-set", "name", plugin.cosmetics().selectedEffect(clan).name());
            }
            case "decor" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "manage_cosmetics")) { msg.send(p, "no-permission"); return; }
                org.bukkit.Material m = a.length > 1 ? org.bukkit.Material.matchMaterial(a[1]) : null;
                if (m == null) { plugin.gui().extra().openCosmetics(p); return; }
                Result r = plugin.cosmetics().setFiller(clan, m);
                if (!r.success()) fail(p, r); else msg.send(p, "cosmetic-filler-set");
            }
            case "dues" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                String mode = a.length > 1 ? a[1].toLowerCase() : "";
                switch (mode) {
                    case "set" -> {
                        long amount = a.length > 2 ? parseAmount(a[2]) : -1;
                        if (amount <= 0) { msg.send(p, "admin-usage", "usage", "/clan dues set <сумма> [mandatory]"); return; }
                        Result r = plugin.bank().setDues(p, amount, a.length > 3 && a[3].equalsIgnoreCase("mandatory"));
                        if (!r.success()) fail(p, r);
                    }
                    case "off" -> { Result r = plugin.bank().setDues(p, 0, false); if (!r.success()) fail(p, r); }
                    case "pay" -> { Result r = plugin.bank().payDues(p); if (!r.success()) fail(p, r); }
                    default -> {
                        long d = plugin.bank().duesAmount(clan);
                        if (d <= 0) msg.send(p, "dues-none");
                        else msg.send(p, "dues-info", "amount", String.valueOf(d), "currency", plugin.bank().currency(),
                                "hours", String.valueOf(plugin.bank().duesPeriodHours()), "mode", plugin.bank().duesMandatory(clan) ? "обязательный" : "добровольный, /clan dues pay");
                    }
                }
            }
            case "goal" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (a.length > 1 && a[1].equalsIgnoreCase("off")) {
                    if (!plugin.roles().has(me, "manage_treasury")) { msg.send(p, "no-permission"); return; }
                    plugin.bank().clearGoal(clan);
                    msg.send(p, "goal-off");
                } else if (a.length > 1) {
                    long amount = parseAmount(a[1]);
                    if (amount <= 0) { msg.send(p, "invalid-number"); return; }
                    Result r = plugin.bank().setGoal(p, amount, String.join(" ", Arrays.copyOfRange(a, 2, a.length)).trim());
                    if (!r.success()) fail(p, r);
                } else {
                    String g = clan.meta.get("goal_amount");
                    if (g == null) { msg.send(p, "goal-none"); return; }
                    long goal = Long.parseLong(g);
                    msg.send(p, "goal-info", "name", clan.meta.getOrDefault("goal_name", ""), "amount", g, "current", String.valueOf(clan.balance),
                            "bar", bar(clan.balance, goal));
                }
            }
            case "title" -> {
                if (clan == null) { msg.send(p, "not-in-clan"); return; }
                if (!plugin.roles().has(me, "manage_cosmetics")) { msg.send(p, "no-permission"); return; }
                String t = String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim();
                if (t.isEmpty() || !plugin.achievements().setTitle(clan, t)) {
                    msg.send(p, "title-unknown", "titles", String.join(", ", plugin.achievements().titles(clan))); return;
                }
                msg.send(p, "title-set", "title", t);
            }
            case "menu" -> plugin.gui().openMain(p);
            default -> msg.send(p, "unknown-command");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        String last = a[a.length - 1].toLowerCase();
        List<String> out = new ArrayList<>();
        if (a.length == 1) out.addAll(SUBS);
        else {
            String sub = a[0].toLowerCase();
            switch (sub) {
                case "invite" -> Bukkit.getOnlinePlayers().forEach(pl -> out.add(pl.getName()));
                case "kick", "transfer", "role" -> {
                    if (a.length == 2 && s instanceof Player p) {
                        Clan c = plugin.clans().getClanOf(p.getUniqueId());
                        if (c != null) plugin.clans().membersOf(c).forEach(m -> out.add(m.name));
                    } else if (a.length == 3 && sub.equals("role")) {
                        if (s instanceof Player pp) { Clan cc = plugin.clans().getClanOf(pp.getUniqueId()); if (cc != null) plugin.roles().forClan(cc.id).forEach(r -> out.add(r.id())); }
                    }
                }
                case "info" -> plugin.clans().allClans().forEach(c -> out.add(c.name));
                case "color" -> out.addAll(plugin.getConfig().getStringList("clan.allowed-colors"));
                case "disband" -> out.add("confirm");
                case "ally" -> { if (a.length == 2) { out.addAll(List.of("accept", "deny")); } plugin.clans().allClans().forEach(c -> out.add(c.name)); }
                case "enemy", "neutral" -> plugin.clans().allClans().forEach(c -> out.add(c.name));
                case "war" -> {
                    if (a.length == 2) { out.add("info"); out.add("join"); plugin.clans().allClans().forEach(c -> out.add(c.name)); }
                    else if (a.length == 3) out.addAll(ru.diamondsmp.clans.manager.ClanWarManager.FORMATS);
                    else if (a.length == 4) plugin.territories().defs().forEach(d -> out.add(d.id()));
                }
                case "top" -> plugin.rankings().categories().forEach(c -> out.add(c.id()));
                case "bank" -> { if (a.length == 2) out.addAll(List.of("top", "history")); }
                case "hat", "hats" -> { if (a.length == 2 && s instanceof Player hp) { plugin.hats().ownedOf(hp.getUniqueId()).forEach(out::add); out.add("off"); } }
                case "newyear" -> {
                    if (a.length == 2) out.addAll(List.of("place", "remove", "effect"));
                    else if (a.length == 3 && a[1].equalsIgnoreCase("place")) out.addAll(ru.diamondsmp.clans.manager.NewYearManager.TYPES);
                    else if (a.length == 3 && a[1].equalsIgnoreCase("effect")) { out.addAll(ru.diamondsmp.clans.manager.NewYearManager.EFFECTS); out.add("off"); }
                }
                case "enterprise" -> { if (a.length == 2) out.add("upgrade"); else if (a.length == 3) plugin.enterprises().defs().forEach(d -> out.add(d.id())); }
                case "market" -> { if (a.length == 2) out.addAll(List.of("sell", "history", "order", "orders", "fill", "cancelorder")); }
                case "roles" -> {
                    if (a.length == 2) out.addAll(List.of("list", "create", "delete", "perm", "set"));
                    else if (s instanceof Player pp) {
                        Clan cc = plugin.clans().getClanOf(pp.getUniqueId());
                        if (cc != null && a.length == 3 && !a[1].equalsIgnoreCase("create")) plugin.roles().forClan(cc.id).forEach(r -> out.add(r.id()));
                        else if (a.length == 4 && a[1].equalsIgnoreCase("perm")) out.addAll(ru.diamondsmp.clans.manager.ClanRoleManager.PERMISSIONS);
                        else if (a.length == 5 && a[1].equalsIgnoreCase("perm")) out.addAll(List.of("add", "remove"));
                        else if (a.length == 4 && a[1].equalsIgnoreCase("set")) out.addAll(List.of("name", "color", "symbol", "priority"));
                    }
                }
                case "dues" -> { if (a.length == 2) out.addAll(List.of("set", "off", "pay")); else if (a.length == 4) out.add("mandatory"); }
                case "goal" -> { if (a.length == 2) out.add("off"); }
                case "banner" -> { if (a.length == 2) out.add("set"); }
                case "emblem" -> plugin.cosmetics().emblems().forEach(e -> out.add(e.id()));
                case "effect" -> plugin.cosmetics().effects().forEach(e -> out.add(e.id()));
                case "decor" -> plugin.cosmetics().fillers().forEach(f -> out.add(f.material().name()));
                default -> { }
            }
        }
        return out.stream().filter(x -> x.toLowerCase().startsWith(last)).collect(Collectors.toList());
    }
}
