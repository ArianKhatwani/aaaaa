package ru.diamondsmp.clans.command;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.*;

import java.util.*;
import java.util.stream.Collectors;

public final class ClanAdminCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBS = List.of("reload", "create", "delete", "level", "exp", "setpoints",
            "addmember", "removemember", "setleader", "stats", "bank", "war", "reset", "territory", "event", "newyear", "cosmetic", "token");
    private final DiamondClans plugin;

    public ClanAdminCommand(DiamondClans plugin) { this.plugin = plugin; }

    private long num(String s) {
        try { long v = Long.parseLong(s); return v; } catch (NumberFormatException e) { return Long.MIN_VALUE; }
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        var msg = plugin.messages();
        var cm = plugin.clans();
        if (a.length == 0) { msg.send(s, "admin-usage", "usage", "/clanadmin <" + String.join("|", SUBS) + ">"); return true; }
        String sub = a[0].toLowerCase();
        if (!SUBS.contains(sub)) { msg.send(s, "unknown-command"); return true; }
        if (!s.hasPermission("diamondclans.admin." + sub)) { msg.send(s, "no-permission"); return true; }
        switch (sub) {
            case "reload" -> { plugin.reloadAll(); msg.send(s, "admin-reload"); }
            case "create" -> {
                if (a.length < 3 || !(s instanceof Player p)) { msg.send(s, "admin-usage", "usage", "/clanadmin create <название> <тег> (игрок)"); return true; }
                Result r = cm.create(p, a[1], a[2], false);
                if (!r.success()) msg.send(s, r.key(), r.args()); else msg.send(s, "admin-done");
            }
            case "delete" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                if (plugin.market().clanHasOffers(c.id)) { msg.send(s, "market-has-offers"); return true; }
                cm.disband(c);
                msg.send(s, "admin-done");
            }
            case "level", "exp", "setpoints" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                long v = a.length > 2 ? num(a[2]) : Long.MIN_VALUE;
                if (v < 0 || v > 1_000_000_000L) { msg.send(s, "invalid-number"); return true; }
                switch (sub) {
                    case "level" -> plugin.levels().setLevel(c, (int) v);
                    case "exp" -> plugin.levels().addExp(c, v, "ADMIN");
                    default -> { c.points = (int) v; cm.repo().saveClan(c); }
                }
                msg.send(s, "admin-done");
            }
            case "addmember" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                OfflinePlayer op = a.length > 2 ? resolve(a[2]) : null;
                if (op == null) { msg.send(s, "player-not-found", "name", a.length > 2 ? a[2] : ""); return true; }
                Result r = cm.join(c, op.getUniqueId(), op.getName() != null ? op.getName() : a[2]);
                if (!r.success()) msg.send(s, r.key(), r.args()); else msg.send(s, "admin-done");
            }
            case "removemember" -> {
                OfflinePlayer op = a.length > 1 ? resolve(a[1]) : null;
                if (op == null || cm.getMember(op.getUniqueId()) == null) { msg.send(s, "player-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                Clan c = cm.getClanOf(op.getUniqueId());
                if (c != null && c.leader.equals(op.getUniqueId())) { msg.send(s, "leader-cannot-leave"); return true; }
                if (plugin.market().hasOffers(op.getUniqueId())) { msg.send(s, "market-has-offers"); return true; }
                cm.removeMember(op.getUniqueId(), "{player} удалён администратором");
                msg.send(s, "admin-done");
            }
            case "setleader" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                ClanMember m = a.length > 2 ? cm.findMemberByName(c, a[2]) : null;
                if (m == null) { msg.send(s, "player-not-in-your-clan", "name", a.length > 2 ? a[2] : ""); return true; }
                cm.setLeader(c, m.uuid);
                msg.send(s, "admin-done");
            }
            case "stats" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                s.sendMessage(Messages.color("&b" + c.name + " &8[" + c.tag + "] &7id=" + c.id + " ур=" + c.level + " опыт=" + c.exp
                        + "/всего " + c.totalExp + " очки=" + c.points + " казна=" + c.balance + " убийств=" + c.kills
                        + " участников=" + cm.membersOf(c).size() + " лидер=" + cm.leaderName(c)));
            }
            case "bank" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                long v = a.length > 2 ? num(a[2]) : 0;
                if (a.length < 3 || v == Long.MIN_VALUE || Math.abs(v) > 1_000_000_000_000L) { msg.send(s, "invalid-number"); return true; }
                long next = c.balance + v;
                if (next < 0) next = 0;
                next = Math.min(next, plugin.bank().capacity(c));
                c.balance = next;
                cm.repo().saveClan(c);
                msg.send(s, "admin-done");
            }
            case "war" -> {
                Clan c1 = a.length > 1 ? cm.findClan(a[1]) : null;
                Clan c2 = a.length > 2 ? cm.findClan(a[2]) : null;
                if (c1 == null || c2 == null || c1.id == c2.id) { msg.send(s, "admin-usage", "usage", "/clanadmin war <клан1> <клан2> [формат] [территория]"); return true; }
                if (plugin.wars().isAtWar(c1.id, c2.id)) { msg.send(s, "war-busy"); return true; }
                String format = a.length > 3 ? a[3].toUpperCase() : "NORMAL";
                if (!ru.diamondsmp.clans.manager.ClanWarManager.FORMATS.contains(format)) { msg.send(s, "war-format-invalid"); return true; }
                plugin.wars().start(c1, c2, format, a.length > 4 ? a[4] : "", 10);
                msg.send(s, "admin-done");
            }
            case "reset" -> {
                Clan c = a.length > 1 ? cm.findClan(a[1]) : null;
                if (c == null) { msg.send(s, "clan-not-found", "name", a.length > 1 ? a[1] : ""); return true; }
                if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) { s.sendMessage(Messages.color("&eПодтвердите: &f/clanadmin reset " + c.name + " confirm")); return true; }
                c.level = 1; c.exp = 0; c.totalExp = 0; c.points = 0; c.balance = 0;
                c.wins = 0; c.losses = 0; c.kills = 0; c.warPoints = 0;
                for (String up : new ArrayList<>(c.upgrades.keySet())) { c.upgrades.remove(up); cm.repo().saveUpgrade(c.id, up, 0); }
                cm.repo().saveClan(c);
                cm.repo().addHistory(c.id, "RESET", "Клан сброшен администратором");
                msg.send(s, "admin-done");
            }
            case "cosmetic" -> {
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                if (a.length < 3) { msg.send(s, "admin-usage", "usage", "/clanadmin cosmetic <give|take|equip|list> <игрок> [убор|all]"); return true; }
                var off = Bukkit.getOfflinePlayerIfCached(a[2]);
                Player online = Bukkit.getPlayerExact(a[2]);
                java.util.UUID uid = online != null ? online.getUniqueId() : off != null ? off.getUniqueId() : null;
                if (uid == null) { msg.send(s, "player-offline", "name", a[2]); return true; }
                String pname = online != null ? online.getName() : a[2];
                var hm = plugin.hats();
                switch (op) {
                    case "list" -> msg.send(s, "cos-admin-list", "player", pname, "list", hm.ownedOf(uid).isEmpty() ? "—" : String.join(", ", hm.ownedOf(uid)));
                    case "give", "take" -> {
                        if (a.length < 4) { msg.send(s, "admin-usage", "usage", "/clanadmin cosmetic " + op + " <игрок> <убор|all>"); return true; }
                        java.util.List<String> ids = a[3].equalsIgnoreCase("all") ? hm.all().stream().map(h -> h.id()).collect(Collectors.toList()) : java.util.List.of(a[3].toLowerCase());
                        for (String id : ids) {
                            if (hm.get(id) == null) { msg.send(s, "hat-unknown", "list", String.join(", ", hm.all().stream().map(h -> h.id()).toList())); return true; }
                            if (op.equals("give")) hm.give(uid, id); else hm.take(uid, id);
                        }
                        msg.send(s, op.equals("give") ? "cos-admin-given" : "cos-admin-taken", "player", pname, "what", a[3]);
                        if (op.equals("give") && online != null) for (String id : ids) msg.send(online, "hat-given", "name", hm.get(id).name());
                    }
                    case "equip" -> {
                        if (online == null || a.length < 4 || hm.get(a[3]) == null) { msg.send(s, "admin-usage", "usage", "/clanadmin cosmetic equip <игрок онлайн> <убор>"); return true; }
                        hm.give(uid, a[3].toLowerCase());
                        Result r = hm.equip(online, a[3].toLowerCase());
                        if (!r.success()) msg.send(s, r.key(), r.args()); else msg.send(s, "admin-done");
                    }
                    default -> msg.send(s, "admin-usage", "usage", "/clanadmin cosmetic <give|take|equip|list> <игрок> [убор|all]");
                }
            }
            case "token" -> {
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                var tk = plugin.tokens();
                switch (op) {
                    case "give" -> {
                        Player t = a.length > 2 ? Bukkit.getPlayerExact(a[2]) : null;
                        if (t == null) { msg.send(s, "player-offline", "name", a.length > 2 ? a[2] : ""); return true; }
                        int n = 1;
                        if (a.length > 3) { try { n = Integer.parseInt(a[3]); } catch (NumberFormatException e) { msg.send(s, "invalid-number"); return true; } }
                        Result r = tk.give(t, n);
                        if (!r.success()) msg.send(s, r.key(), r.args()); else msg.send(s, "token-given", "player", t.getName(), "amount", String.valueOf(n));
                    }
                    case "spawn" -> {
                        if (a.length < 3) { msg.send(s, "admin-usage", "usage", "/clanadmin token spawn <моб> [мир x y z]"); return true; }
                        org.bukkit.Location loc = null;
                        if (a.length >= 7) {
                            org.bukkit.World w = Bukkit.getWorld(a[3]);
                            try { if (w != null) loc = new org.bukkit.Location(w, Double.parseDouble(a[4]), Double.parseDouble(a[5]), Double.parseDouble(a[6])); }
                            catch (NumberFormatException ignored) { }
                        } else if (s instanceof Player sp) loc = sp.getLocation();
                        if (loc == null) { msg.send(s, "admin-usage", "usage", "/clanadmin token spawn <моб> [мир x y z]"); return true; }
                        Result r = tk.spawnGuaranteed(a[2], loc);
                        if (!r.success()) msg.send(s, r.key(), r.args());
                        else msg.send(s, "token-spawned", "mob", a[2].toUpperCase(), "world", loc.getWorld().getName(),
                                "x", String.valueOf(loc.getBlockX()), "y", String.valueOf(loc.getBlockY()), "z", String.valueOf(loc.getBlockZ()));
                    }
                    case "test" -> {
                        Player t = a.length > 2 ? Bukkit.getPlayerExact(a[2]) : (s instanceof Player sp2 ? sp2 : null);
                        if (t == null) { msg.send(s, "player-offline", "name", a.length > 2 ? a[2] : ""); return true; }
                        tk.test(t);
                        msg.send(s, "token-test", "player", t.getName());
                    }
                    case "log" -> tk.showLog(s, a.length > 2 ? (a[2].matches("\\d+") ? Integer.parseInt(a[2]) : 10) : 10);
                    default -> msg.send(s, "admin-usage", "usage", "/clanadmin token <give <игрок> [кол-во]|spawn <моб> [мир x y z]|test [игрок]|log [n]>");
                }
            }
            case "newyear" -> {
                var ny = plugin.newYear();
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                switch (op) {
                    case "open" -> { ny.setOpen(true); msg.send(s, "admin-done"); }
                    case "close" -> { ny.setOpen(false); msg.send(s, "admin-done"); }
                    case "status" -> msg.send(s, "ny-status", "state", ny.isOpen() ? "&aОТКРЫТА" : "&cЗАКРЫТА",
                            "count", String.valueOf(ny.structureCount()), "effects", String.valueOf(ny.effectCount()));
                    case "clear" -> {
                        if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) { s.sendMessage(Messages.color("&eПодтвердите: &f/clanadmin newyear clear confirm")); return true; }
                        msg.send(s, "ny-cleared", "count", String.valueOf(ny.clear(-1)));
                    }
                    case "advent" -> {
                        String ao = a.length > 2 ? a[2].toLowerCase() : "";
                        switch (ao) {
                            case "place" -> {
                                org.bukkit.Location loc = null;
                                double yaw = 0;
                                if (a.length >= 7) {
                                    org.bukkit.World w = Bukkit.getWorld(a[3]);
                                    try { if (w != null) loc = new org.bukkit.Location(w, Double.parseDouble(a[4]), Double.parseDouble(a[5]), Double.parseDouble(a[6])); }
                                    catch (NumberFormatException ignored) { }
                                } else if (s instanceof Player ap) {
                                    loc = ap.getLocation();
                                    yaw = Math.round((ap.getLocation().getYaw() + 180) / 45.0) * 45.0;
                                }
                                if (loc == null) { msg.send(s, "admin-usage", "usage", "/clanadmin newyear advent place [мир x y z]"); return true; }
                                var st = ny.placeAdvent(loc, yaw);
                                msg.send(s, "advent-placed", "id", String.valueOf(st.id()), "world", st.world(), "x", String.valueOf((long) st.x()), "y", String.valueOf((long) st.y()), "z", String.valueOf((long) st.z()));
                            }
                            case "remove" -> {
                                Integer rid = null;
                                if (a.length > 3) { try { rid = Integer.parseInt(a[3]); } catch (NumberFormatException ignored) { } }
                                else if (s instanceof Player ap2) { var near = ny.nearestAdvent(ap2.getLocation(), 10); if (near != null) rid = near.id(); }
                                if (rid == null || !ny.removeAdvent(rid)) { msg.send(s, "advent-none"); return true; }
                                msg.send(s, "advent-removed", "id", String.valueOf(rid));
                            }
                            case "list" -> {
                                for (var st : ny.adventList())
                                    s.sendMessage(plugin.messages().component("advent-list-line", "id", String.valueOf(st.id()), "world", st.world(),
                                            "x", String.valueOf((long) st.x()), "y", String.valueOf((long) st.y()), "z", String.valueOf((long) st.z())));
                            }
                            case "tp" -> {
                                var st = a.length > 3 ? ny.adventById(a[3].matches("\\d+") ? Integer.parseInt(a[3]) : -1) : null;
                                var w = st == null ? null : Bukkit.getWorld(st.world());
                                if (st == null || w == null || !(s instanceof Player ap3)) { msg.send(s, "advent-none"); return true; }
                                ap3.teleport(new org.bukkit.Location(w, st.x(), st.y(), st.z()));
                            }
                            default -> msg.send(s, "admin-usage", "usage", "/clanadmin newyear advent <place [мир x y z]|remove [id]|list|tp <id>>");
                        }
                    }
                    default -> msg.send(s, "admin-usage", "usage", "/clanadmin newyear <open|close|status|clear confirm|advent ...>");
                }
            }
            case "event" -> {
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                if (op.equals("stop")) { plugin.events().stop(); msg.send(s, "admin-done"); return true; }
                if (!op.equals("start") || a.length < 3 || !ru.diamondsmp.clans.manager.ClanEventManager.TYPES.contains(a[2].toUpperCase())) { msg.send(s, "event-admin-usage"); return true; }
                if (plugin.events().isActive()) { msg.send(s, "event-busy"); return true; }
                if (!plugin.events().start(a[2])) { msg.send(s, "event-spawn-failed"); return true; }
                msg.send(s, "admin-done");
            }
            case "territory" -> {
                String op = a.length > 1 ? a[1].toLowerCase() : "";
                var tm = plugin.territories();
                switch (op) {
                    case "create" -> {
                        if (a.length < 4 || !(s instanceof Player p)) { msg.send(s, "admin-usage", "usage", "/clanadmin territory create <id> <тип> [радиус] (игрок)"); return true; }
                        double radius = a.length > 4 ? num(a[4]) : 0;
                        if (!tm.createDef(a[2], a[3], radius, p.getLocation())) { s.sendMessage(Messages.color("&cНе удалось создать (id занят/неверный тип/ошибка записи).")); return true; }
                        msg.send(s, "admin-done");
                    }
                    case "delete" -> {
                        if (a.length < 3 || !tm.deleteDef(a[2])) { s.sendMessage(Messages.color("&cТерритория не найдена.")); return true; }
                        msg.send(s, "admin-done");
                    }
                    case "setowner" -> {
                        if (a.length < 4 || tm.def(a[2]) == null) { msg.send(s, "admin-usage", "usage", "/clanadmin territory setowner <id> <клан|none>"); return true; }
                        Clan c = a[3].equalsIgnoreCase("none") ? null : cm.findClan(a[3]);
                        if (c == null && !a[3].equalsIgnoreCase("none")) { msg.send(s, "clan-not-found", "name", a[3]); return true; }
                        tm.setOwner(a[2], c);
                        msg.send(s, "admin-done");
                    }
                    case "list" -> {
                        for (var d : tm.defs()) {
                            Clan o = tm.owner(d.id());
                            s.sendMessage(Messages.color("&7- &f" + d.id() + " &8(" + d.type() + ", " + d.world() + " " + (long) d.x() + "," + (long) d.z() + ") &7владелец: " + (o == null ? "—" : o.name)));
                        }
                    }
                    default -> msg.send(s, "admin-usage", "usage", "/clanadmin territory <create|delete|setowner|list>");
                }
            }
            default -> { }
        }
        return true;
    }

    private OfflinePlayer resolve(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p != null) return p;
        OfflinePlayer op = Bukkit.getOfflinePlayerIfCached(name);
        return op;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        String last = a[a.length - 1].toLowerCase();
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String sub : SUBS) if (s.hasPermission("diamondclans.admin." + sub)) out.add(sub);
        } else if (a.length == 2 && !a[0].equalsIgnoreCase("reload") && !a[0].equalsIgnoreCase("create") && !a[0].equalsIgnoreCase("removemember") && !a[0].equalsIgnoreCase("territory") && !a[0].equalsIgnoreCase("event") && !a[0].equalsIgnoreCase("newyear") && !a[0].equalsIgnoreCase("cosmetic") && !a[0].equalsIgnoreCase("token")) {
            plugin.clans().allClans().forEach(c -> out.add(c.name));
        } else if (a.length == 2 && a[0].equalsIgnoreCase("removemember")) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (a.length == 3 && a[0].equalsIgnoreCase("addmember")) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (a[0].equalsIgnoreCase("cosmetic")) {
            if (a.length == 2) out.addAll(List.of("give", "take", "equip", "list"));
            else if (a.length == 3) Bukkit.getOnlinePlayers().forEach(pl -> out.add(pl.getName()));
            else if (a.length == 4 && !a[1].equalsIgnoreCase("list")) { plugin.hats().all().forEach(h -> out.add(h.id())); out.add("all"); }
        } else if (a[0].equalsIgnoreCase("token")) {
            if (a.length == 2) out.addAll(List.of("give", "spawn", "test", "log"));
            else if (a.length == 3 && (a[1].equalsIgnoreCase("give") || a[1].equalsIgnoreCase("test"))) Bukkit.getOnlinePlayers().forEach(pl -> out.add(pl.getName()));
            else if (a.length == 3 && a[1].equalsIgnoreCase("spawn")) out.addAll(plugin.tokens().mobNames());
        } else if (a[0].equalsIgnoreCase("newyear")) {
            if (a.length == 3 && a[1].equalsIgnoreCase("advent")) out.addAll(List.of("place", "remove", "list", "tp"));
            else if (a.length == 2) out.addAll(List.of("open", "close", "status", "clear", "advent"));
            else if (a.length == 3 && a[1].equalsIgnoreCase("clear")) out.add("confirm");
        } else if (a[0].equalsIgnoreCase("event")) {
            if (a.length == 2) out.addAll(List.of("start", "stop"));
            else if (a.length == 3 && a[1].equalsIgnoreCase("start")) out.addAll(ru.diamondsmp.clans.manager.ClanEventManager.TYPES);
        } else if (a[0].equalsIgnoreCase("territory")) {
            if (a.length == 2) out.addAll(List.of("create", "delete", "setowner", "list"));
            else if (a.length == 3 && !a[1].equalsIgnoreCase("create") && !a[1].equalsIgnoreCase("list")) plugin.territories().defs().forEach(d -> out.add(d.id()));
            else if (a.length == 4 && a[1].equalsIgnoreCase("create")) out.addAll(List.of("NORMAL", "RESOURCE", "WAR", "ELITE", "LEGENDARY"));
            else if (a.length == 4 && a[1].equalsIgnoreCase("setowner")) { out.add("none"); plugin.clans().allClans().forEach(c -> out.add(c.name)); }
        } else if (a.length == 3 && a[0].equalsIgnoreCase("war")) {
            plugin.clans().allClans().forEach(c -> out.add(c.name));
        } else if (a.length == 3 && a[0].equalsIgnoreCase("setleader")) {
            Clan c = plugin.clans().findClan(a[1]);
            if (c != null) plugin.clans().membersOf(c).forEach(m -> out.add(m.name));
        }
        return out.stream().filter(x -> x.toLowerCase().startsWith(last)).collect(Collectors.toList());
    }
}
