package ru.diamondsmp.clans.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import ru.diamondsmp.clans.Messages;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.manager.*;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.QuestInstance;
import ru.diamondsmp.clans.model.War;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;

/** Меню: задания, достижения, история, рейтинги, дипломатия, территории, войны. */
public final class ExtraMenus {
    private final DiamondClans plugin;
    private final GuiManager gui;

    ExtraMenus(DiamondClans plugin, GuiManager gui) { this.plugin = plugin; this.gui = gui; }

    private static String bar(long cur, long max, int len) {
        double r = max <= 0 ? 1 : Math.min(1.0, (double) cur / max);
        int f = (int) Math.round(r * len);
        StringBuilder sb = new StringBuilder("&a");
        for (int i = 0; i < len; i++) { if (i == f) sb.append("&7"); sb.append("█"); }
        return sb.toString();
    }

    private static String timeLeft(long ms) {
        long m = Math.max(0, ms / 60_000L);
        return (m / 60) + " ч " + (m % 60) + " мин";
    }

    // ---------- задания ----------
    public void openQuests(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        plugin.quests().ensure(c);
        GuiManager.ClanGui g = gui.create(6, "&8Задания клана");
        int[][] rows = {{10, 11, 12, 13, 14, 15, 16}, {19, 20, 21, 22, 23, 24, 25}, {28, 29, 30, 31, 32, 33, 34}, {37, 38, 39, 40, 41, 42, 43}};
        String[] titles = {"&eЕжедневное", "&6Еженедельное", "&dСезонное", "&bИспытание"};
        long now = System.currentTimeMillis();
        for (int r = 0; r < ClanQuestManager.PERIODS.size(); r++) {
            String period = ClanQuestManager.PERIODS.get(r);
            int i = 0;
            for (QuestInstance q : c.quests) {
                if (!q.period.equals(period) || i >= rows[r].length) continue;
                var t = plugin.quests().template(period, q.template);
                if (t == null) continue;
                gui.set(g, rows[r][i++], GuiManager.item(q.completed ? Material.LIME_DYE : t.icon(), titles[r] + ": &f" + t.name(),
                        "&7Прогресс: &f" + q.progress + "&7/&f" + q.target + (q.completed ? " &a✔" : ""),
                        bar(q.progress, q.target, 20),
                        "&7Награда: &b" + t.exp() + " опыта&7, &6" + t.balance() + "&7, &d" + t.points() + " очк.",
                        "&7Осталось: &f" + timeLeft(q.expiresAt - now)), null);
            }
        }
        gui.back(g, 49, p);
        p.openInventory(g.inv);
    }

    // ---------- достижения ----------
    public void openAchievements(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        GuiManager.ClanGui g = gui.create(6, "&8Достижения клана");
        int slot = 0;
        for (var d : plugin.achievements().all()) {
            if (slot >= 45) break;
            boolean got = c.achievements.containsKey(d.id());
            long cur = Math.min(plugin.achievements().stat(c, d.stat()), d.target());
            List<String> lore = new ArrayList<>();
            lore.add("&7" + d.description());
            lore.add(got ? "&a✔ Получено" : "&7Прогресс: &f" + cur + "&7/&f" + d.target());
            lore.add("&7Награда: &b" + d.exp() + " опыта&7, &d" + d.points() + " очк.");
            if (d.balance() > 0) lore.add("&7Деньги: &6" + d.balance());
            if (!d.title().isEmpty()) lore.add("&7Титул: &e" + d.title());
            gui.set(g, slot++, GuiManager.item(got ? d.icon() : Material.GRAY_DYE, (got ? "&6" : "&8") + d.name(), lore.toArray(new String[0])), null);
        }
        String titles = String.join(", ", plugin.achievements().titles(c));
        gui.set(g, 49, GuiManager.item(Material.NAME_TAG, "&eТитулы клана", "&7Доступные: &f" + (titles.isEmpty() ? "—" : titles),
                "&7Выбрать: &f/clan title <титул>"), null);
        gui.back(g, 45, p);
        p.openInventory(g.inv);
    }

    // ---------- история ----------
    public void openHistory(Player p, int page) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        final int perPage = 28;
        plugin.extra().loadHistory(c.id, page * perPage, perPage + 1, rows -> {
            if (!p.isOnline()) return;
            boolean more = rows.size() > perPage;
            GuiManager.ClanGui g = gui.create(5, "&8История клана &7(стр. " + (page + 1) + ")");
            SimpleDateFormat df = new SimpleDateFormat("dd.MM.yy HH:mm");
            int[] slots = new int[28];
            int k = 0;
            for (int r = 1; r <= 4; r++) for (int col = 1; col <= 7; col++) slots[k++] = r * 9 + col;
            for (int i = 0; i < rows.size() && i < perPage; i++) {
                var h = rows.get(i);
                Material m = switch (h.type()) {
                    case "WAR" -> Material.IRON_SWORD;
                    case "CAPTURE" -> Material.WHITE_BANNER;
                    case "LEVEL" -> Material.EXPERIENCE_BOTTLE;
                    case "ACHIEVEMENT" -> Material.GOLDEN_APPLE;
                    case "QUEST" -> Material.WRITABLE_BOOK;
                    case "JOIN", "LEAVE" -> Material.PLAYER_HEAD;
                    case "LEADER" -> Material.GOLDEN_HELMET;
                    case "DIPLOMACY" -> Material.LEAD;
                    case "UPGRADE" -> Material.NETHER_STAR;
                    case "RENAME" -> Material.NAME_TAG;
                    case "CREATE" -> Material.BEACON;
                    default -> Material.PAPER;
                };
                gui.set(g, slots[i], GuiManager.item(m, "&f" + h.text(), "&7" + df.format(new Date(h.ts()))), null);
            }
            if (page > 0) gui.set(g, 36, GuiManager.item(Material.ARROW, "&e← Предыдущая"), e -> openHistory(p, page - 1));
            if (more) gui.set(g, 44, GuiManager.item(Material.ARROW, "&eСледующая →"), e -> openHistory(p, page + 1));
            gui.back(g, 40, p);
            p.openInventory(g.inv);
        }, r -> org.bukkit.Bukkit.getScheduler().runTask(plugin, r));
    }

    // ---------- рейтинги ----------
    public void openRankings(Player p, String category) {
        var rm = plugin.rankings();
        var cat = rm.category(category);
        if (cat == null) cat = rm.categories().iterator().next();
        final var sel = cat;
        GuiManager.ClanGui g = gui.create(6, "&8Рейтинг: &6" + sel.name());
        int i = 0;
        Material[] icons = {Material.GOLDEN_HELMET, Material.IRON_SWORD, Material.SKELETON_SKULL, Material.WHITE_BANNER,
                Material.GOLD_BLOCK, Material.EXPERIENCE_BOTTLE, Material.NETHERITE_SWORD, Material.GOLDEN_APPLE};
        for (var c : rm.categories()) {
            final String id = c.id();
            gui.set(g, i, GuiManager.item(icons[i % icons.length], (c.id().equals(sel.id()) ? "&a" : "&7") + c.name(), "&7Нажмите, чтобы открыть"), e -> openRankings(p, id));
            i++;
        }
        int[] slots = {19, 20, 21, 22, 23, 24, 25, 29, 30, 31};
        int pos = 0;
        for (var e : rm.top(sel.id(), plugin.getConfig().getInt("rankings.size", 10))) {
            if (pos >= slots.length) break;
            gui.set(g, slots[pos], GuiManager.item(pos == 0 ? Material.GOLD_BLOCK : pos < 3 ? Material.IRON_BLOCK : Material.COAL_BLOCK,
                    "&f#" + (pos + 1) + " &b" + e.clan().name + " &8[" + e.clan().color + e.clan().tag + "&8]",
                    "&7" + sel.name() + ": &f" + rm.display(sel.id(), e)), null);
            pos++;
        }
        gui.back(g, 45, p);
        p.openInventory(g.inv);
    }

    // ---------- дипломатия ----------
    public void openDiplomacy(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        GuiManager.ClanGui g = gui.create(4, "&8Дипломатия");
        var dm = plugin.diplomacy();
        List<String> allies = new ArrayList<>(), enemies = new ArrayList<>();
        for (Clan a : dm.related(c, ClanDiplomacyManager.Relation.ALLY)) allies.add("&a" + a.name + " &8[" + a.color + a.tag + "&8] &7онлайн: &f" + dm.onlineCount(a));
        for (Clan a : dm.related(c, ClanDiplomacyManager.Relation.ENEMY)) enemies.add("&c" + a.name + " &8[" + a.color + a.tag + "&8]");
        if (allies.isEmpty()) allies.add("&8нет");
        if (enemies.isEmpty()) enemies.add("&8нет");
        allies.add(0, "&7Союзники:");
        enemies.add(0, "&7Враги:");
        gui.set(g, 11, GuiManager.item(Material.LIME_BANNER, "&aСоюзники", allies.toArray(new String[0])), null);
        gui.set(g, 15, GuiManager.item(Material.RED_BANNER, "&cВраги", enemies.toArray(new String[0])), null);
        gui.set(g, 22, GuiManager.item(Material.PAPER, "&7Команды", "&f/clan ally <клан>", "&f/clan enemy <клан>", "&f/clan neutral <клан>"), null);
        gui.back(g, 31, p);
        p.openInventory(g.inv);
    }

    // ---------- территории ----------
    public void openTerritories(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        GuiManager.ClanGui g = gui.create(5, "&8Территории");
        int[] slots = new int[28];
        int k = 0;
        for (int r = 1; r <= 3; r++) for (int col = 1; col <= 7; col++) slots[k++] = r * 9 + col;
        int i = 0;
        var tm = plugin.territories();
        for (var d : tm.defs()) {
            if (i >= 21) break;
            Clan owner = tm.owner(d.id());
            Material m = switch (d.type()) {
                case "RESOURCE" -> Material.EMERALD_BLOCK;
                case "WAR" -> Material.RED_BANNER;
                case "ELITE" -> Material.AMETHYST_BLOCK;
                case "LEGENDARY" -> Material.GOLD_BLOCK;
                default -> Material.STONE;
            };
            gui.set(g, slots[i++], GuiManager.item(m, tm.typeColor(d.type()) + d.name(),
                    "&7Тип: " + tm.typeColor(d.type()) + tm.typeName(d.type()),
                    "&7Владелец: " + (owner == null ? "&8никто" : owner.color + owner.name),
                    "&7Мир: &f" + d.world() + " &7X: &f" + (long) d.x() + " &7Z: &f" + (long) d.z(),
                    "&7Радиус: &f" + (long) d.radius() + " &7Захват: &f" + d.captureSeconds() + " с",
                    "&7Награда: &b" + d.rewardExp() + " опыта&7, &6" + d.rewardBalance()), null);
        }
        gui.set(g, 40, GuiManager.item(Material.WHITE_BANNER, "&fВаши территории: &b" + tm.countOwned(c.id)), null);
        gui.back(g, 36, p);
        p.openInventory(g.inv);
    }

    // ---------- войны ----------
    public void openWars(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        var wm = plugin.wars();
        War cur = wm.warOf(c.id);
        List<String> curLore = new ArrayList<>();
        if (cur == null) curLore.add("&7Активной войны нет. &f/clan war <клан>");
        else {
            curLore.add("&7" + cur.nameA + " &f" + cur.scoreA + " &7: &f" + cur.scoreB + " &7" + cur.nameB);
            curLore.add("&7Статус: &f" + (cur.state.equals("PREP") ? "подготовка" : "бой") + " &7| осталось: &f" + wm.timeLeft(cur));
            curLore.add("&7Формат: &f" + cur.format);
        }
        plugin.extra().loadRecentWars(c.id, 10, list -> {
            if (!p.isOnline()) return;
            GuiManager.ClanGui g = gui.create(4, "&8Войны клана");
            gui.set(g, 4, GuiManager.item(Material.IRON_SWORD, "&cТекущая война", curLore.toArray(new String[0])), null);
            SimpleDateFormat df = new SimpleDateFormat("dd.MM HH:mm");
            gui.set(g, 13, GuiManager.item(Material.GOLDEN_SWORD, "&6Статистика", "&7Победы: &a" + c.wins, "&7Поражения: &c" + c.losses, "&7Очки войны: &f" + c.warPoints), null);
            int[] slots = {19, 20, 21, 22, 23, 24, 25};
            for (int i = 0; i < list.size() && i < slots.length; i++) {
                War w = list.get(i);
                boolean win = w.winner == c.id, draw = w.winner == 0;
                gui.set(g, slots[i], GuiManager.item(draw ? Material.GRAY_DYE : win ? Material.LIME_DYE : Material.RED_DYE,
                        (draw ? "&7Ничья" : win ? "&aПобеда" : "&cПоражение") + " &f" + w.nameA + " vs " + w.nameB,
                        "&7Счёт: &f" + w.scoreA + ":" + w.scoreB, "&7Формат: &f" + w.format, "&7" + df.format(new Date(w.endTs))), null);
            }
            gui.back(g, 31, p);
            p.openInventory(g.inv);
        }, r -> org.bukkit.Bukkit.getScheduler().runTask(plugin, r));
    }

    // ---------- клановый рынок ----------
    public void openMarket(Player p, int page) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        var mm = plugin.market();
        List<ClanMarketManager.Offer> all = mm.offersOf(c.id);
        final int perPage = 28;
        int pages = Math.max(1, (all.size() + perPage - 1) / perPage);
        int pg = Math.max(0, Math.min(page, pages - 1));
        GuiManager.ClanGui g = gui.create(6, "&8Клановый рынок &7(" + (pg + 1) + "/" + pages + ")");
        int[] slots = new int[28];
        int k = 0;
        for (int r = 1; r <= 4; r++) for (int col = 1; col <= 7; col++) slots[k++] = r * 9 + col;
        for (int i = 0; i < perPage && pg * perPage + i < all.size(); i++) {
            var o = all.get(pg * perPage + i);
            ItemStack shown = o.item().clone();
            ItemMeta meta = shown.getItemMeta();
            List<Component> lore = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            boolean mine = o.seller().equals(p.getUniqueId());
            lore.add(Messages.color("&8────────────"));
            lore.add(Messages.color("&7Продавец: &f" + o.sellerName()));
            lore.add(Messages.color("&7Цена: &6" + o.price() + " " + plugin.bank().currency()));
            lore.add(Messages.color(mine ? "&cПКМ — снять с продажи" : "&aЛКМ — купить"));
            meta.lore(lore);
            shown.setItemMeta(meta);
            final int id = o.id();
            gui.set(g, slots[i], shown, e -> {
                if (e.getClick() == ClickType.RIGHT && mine) {
                    var r = mm.cancel(p, id);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                } else if (e.getClick() == ClickType.LEFT && !mine) {
                    var r = mm.buy(p, id);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                }
                openMarket(p, pg);
            });
        }
        if (pg > 0) gui.set(g, 45, GuiManager.item(Material.ARROW, "&e← Назад"), e -> openMarket(p, pg - 1));
        if (pg < pages - 1) gui.set(g, 53, GuiManager.item(Material.ARROW, "&eВперёд →"), e -> openMarket(p, pg + 1));
        gui.set(g, 49, GuiManager.item(Material.EMERALD, "&aПродать предмет", "&7Возьмите предмет в руку и введите",
                "&f/clan market sell <цена>", "&7Комиссия клану: &f" + mm.feePercent(c) + "%"), null);
        gui.set(g, 48, GuiManager.item(Material.ARROW, "&e← Главное меню"), e -> gui.openMain(p));
        gui.set(g, 50, GuiManager.item(Material.HOPPER, "&6Заказы казны", "&7Казна покупает ресурсы у участников"), e -> openOrders(p));
        p.openInventory(g.inv);
    }

    // ---------- косметика ----------
    public void openCosmetics(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        var cm = plugin.cosmetics();
        boolean can = plugin.clans().hasPermission(p.getUniqueId(), "manage_cosmetics");
        GuiManager.ClanGui g = gui.create(6, "&8Косметика клана");
        int i = 0;
        String curEmblem = c.meta.getOrDefault("emblem", "");
        for (var e : cm.emblems()) {
            if (i >= 8) break;
            final String id = e.id();
            gui.set(g, 9 + i++, GuiManager.item(e.icon(), (id.equals(curEmblem) ? "&a" : "&f") + "Эмблема: " + e.name(),
                    can ? "&7Нажмите, чтобы выбрать" : "&8Нет прав"), can ? ev -> { cm.setEmblem(c, id); openCosmetics(p); } : null);
        }
        i = 0;
        var curEff = cm.selectedEffect(c);
        for (var e : cm.effects()) {
            if (i >= 8) break;
            final String id = e.id();
            boolean unlocked = c.level >= e.minLevel();
            gui.set(g, 27 + i++, GuiManager.item(unlocked ? Material.FIREWORK_STAR : Material.BARRIER,
                    (curEff != null && id.equals(curEff.id()) ? "&a" : unlocked ? "&f" : "&8") + "Эффект: " + e.name(),
                    unlocked ? (can ? "&7Нажмите, чтобы выбрать" : "&8Нет прав") : "&cУровень клана: " + e.minLevel()),
                    unlocked && can ? ev -> { cm.setEffect(c, id); openCosmetics(p); } : null);
        }
        i = 0;
        var curFiller = cm.filler(c);
        for (var f : cm.fillers()) {
            if (i >= 8) break;
            final Material m = f.material();
            boolean unlocked = c.level >= f.minLevel();
            gui.set(g, 45 + i++, GuiManager.item(m, (m == curFiller ? "&a" : unlocked ? "&f" : "&8") + "Рамка: " + f.name(),
                    unlocked ? (can ? "&7Нажмите, чтобы выбрать" : "&8Нет прав") : "&cУровень клана: " + f.minLevel()),
                    unlocked && can ? ev -> { cm.setFiller(c, m); openCosmetics(p); } : null);
        }
        gui.set(g, 2, GuiManager.item(Material.DIAMOND_HELMET, "&d3D головные уборы", "&7Шляпы, короны, нимбы..."), e -> openHats(p));
        gui.set(g, 4, GuiManager.item(plugin.newYear().isOpen() ? Material.SPRUCE_SAPLING : Material.BARRIER,
                plugin.newYear().isOpen() ? "&a&lНовогодняя косметика" : "&c&lНовогодняя косметика (закрыта)",
                "&7Ёлка, снеговик, подарки, эффекты"), e -> openNewYear(p));
        gui.set(g, 22, GuiManager.item(Material.WHITE_BANNER, "&fФлаг клана", "&7ЛКМ — получить флаг (&f/clan banner&7)",
                "&7Сохранить баннер из руки: &f/clan banner set"), ev -> { var r = cm.giveBanner(p, c);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args()); else plugin.messages().send(p, "cosmetic-banner-given"); });
        gui.back(g, 40, p);
        p.openInventory(g.inv);
    }

    // ---------- роли и права ----------
    public void openRoles(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        boolean leader = c.leader.equals(p.getUniqueId());
        GuiManager.ClanGui g = gui.create(5, "&8Роли клана");
        int[] slots = new int[21];
        int k = 0;
        for (int r = 1; r <= 3; r++) for (int col = 1; col <= 7; col++) slots[k++] = r * 9 + col;
        var rm = plugin.roles();
        int i = 0;
        for (var r : rm.forClan(c.id)) {
            if (i >= slots.length) break;
            final String id = r.id();
            boolean builtin = rm.isBuiltin(id);
            List<String> lore = new ArrayList<>();
            lore.add("&7Приоритет: &f" + r.priority() + (builtin ? " &8(встроенная)" : " &8(собственная)"));
            for (String perm : ru.diamondsmp.clans.manager.ClanRoleManager.PERMISSIONS)
                lore.add((rm.permsOf(c.id, id).contains(perm) ? "&a✔ " : "&8✘ ") + "&7" + perm);
            if (leader && !id.equals(rm.leaderRoleId())) {
                lore.add("&eЛКМ — редактировать права");
                if (!builtin) lore.add("&cShift+ПКМ — удалить роль");
            }
            Consumer<org.bukkit.event.inventory.InventoryClickEvent> action = null;
            if (leader && !id.equals(rm.leaderRoleId())) action = e -> {
                if (e.getClick() == ClickType.SHIFT_RIGHT && !builtin) {
                    var res = rm.delete(c, id);
                    if (!res.success()) plugin.messages().send(p, res.key(), res.args());
                    openRoles(p);
                } else if (e.getClick() == ClickType.LEFT) openRolePerms(p, id);
            };
            gui.set(g, slots[i++], GuiManager.item(r.symbol().isEmpty() ? Material.NAME_TAG : Material.WRITABLE_BOOK, r.color() + r.name(), lore.toArray(new String[0])), action);
        }
        gui.set(g, 40, GuiManager.item(Material.PAPER, "&7Создать роль", "&f/clan roles create <id> <приоритет> <название>"), null);
        gui.back(g, 36, p);
        p.openInventory(g.inv);
    }

    public void openRolePerms(Player p, String roleId) {
        Clan c = gui.clanOf(p);
        if (c == null || !c.leader.equals(p.getUniqueId())) return;
        var rm = plugin.roles();
        if (!rm.exists(roleId)) { openRoles(p); return; }
        var role = rm.get(roleId);
        GuiManager.ClanGui g = gui.create(4, "&8Права: &f" + role.name());
        int i = 0;
        for (String perm : ru.diamondsmp.clans.manager.ClanRoleManager.PERMISSIONS) {
            boolean on = rm.permsOf(c.id, roleId).contains(perm);
            gui.set(g, 10 + (i < 7 ? i : i + 2), GuiManager.item(on ? Material.LIME_DYE : Material.GRAY_DYE, (on ? "&a" : "&7") + perm,
                    on ? "&7Включено. Нажмите, чтобы выключить" : "&7Выключено. Нажмите, чтобы включить"), e -> {
                var res = rm.setPermission(c, roleId, perm, !on);
                if (!res.success()) plugin.messages().send(p, res.key(), res.args());
                openRolePerms(p, roleId);
            });
            i++;
        }
        gui.set(g, 31, GuiManager.item(Material.ARROW, "&e← К списку ролей"), e -> openRoles(p));
        p.openInventory(g.inv);
    }

    // ---------- предприятия ----------
    public void openEnterprises(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        var em = plugin.enterprises();
        GuiManager.ClanGui g = gui.create(4, "&8Предприятия клана");
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 20, 21, 22, 23, 24};
        int i = 0;
        for (var d : em.defs()) {
            if (i >= slots.length) break;
            int cur = em.level(c, d.id());
            boolean max = cur >= d.maxLevel();
            List<String> lore = new ArrayList<>();
            lore.add("&7Уровень: &f" + cur + "&7/&f" + d.maxLevel());
            if (cur > 0) lore.add("&7Доход: &6" + em.incomePerPeriod(c, d, cur) + " &7за " + em.periodMinutes() + " мин");
            if (max) lore.add("&6Максимальный уровень");
            else {
                lore.add("&7Следующий уровень: доход &6" + em.incomePerPeriod(c, d, cur + 1) + "&7, цена &6" + d.costs()[cur]);
                lore.add((c.level >= d.minClanLevel() ? "&a✔" : "&c✘") + " &7Уровень клана: " + d.minClanLevel());
                if (!d.requiresTerritory().isEmpty())
                    lore.add((em.territoryOk(c, d) ? "&a✔" : "&c✘") + " &7Территория: " + plugin.territories().typeName(d.requiresTerritory()));
                lore.add("&eНажмите — купить/улучшить за счёт казны");
            }
            final String id = d.id();
            gui.set(g, slots[i++], GuiManager.item(d.icon(), d.name(), lore.toArray(new String[0])), e -> {
                var r = em.upgrade(p, id);
                if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                openEnterprises(p);
            });
        }
        gui.set(g, 31, GuiManager.item(Material.COOKIE, "&6Казна: &f" + c.balance + " " + plugin.bank().currency(), "&7Предприятия платят в казну каждые " + em.periodMinutes() + " мин."), null);
        gui.back(g, 27, p);
        p.openInventory(g.inv);
    }

    // ---------- заказы казны ----------
    public void openOrders(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        boolean canManage = plugin.clans().hasPermission(p.getUniqueId(), "manage_treasury");
        GuiManager.ClanGui g = gui.create(5, "&8Заказы казны");
        int[] slots = new int[21];
        int k = 0;
        for (int r = 1; r <= 3; r++) for (int col = 1; col <= 7; col++) slots[k++] = r * 9 + col;
        int i = 0;
        for (var o : plugin.market().ordersOf(c.id)) {
            if (i >= slots.length) break;
            final int id = o.id();
            List<String> lore = new ArrayList<>();
            lore.add("&7Нужно: &f" + o.remaining() + " шт.");
            lore.add("&7Цена за шт.: &6" + o.unit());
            lore.add("&aЛКМ — продать всё возможное");
            if (canManage) lore.add("&cShift+ПКМ — отменить заказ");
            gui.set(g, slots[i++], GuiManager.item(o.material(), "&f#" + id + " &7" + o.material().name(), lore.toArray(new String[0])), e -> {
                if (e.getClick() == ClickType.SHIFT_RIGHT && canManage) {
                    var r = plugin.market().cancelOrder(p, id);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                } else if (e.getClick() == ClickType.LEFT) {
                    var r = plugin.market().fillOrder(p, id, 0);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                }
                openOrders(p);
            });
        }
        gui.set(g, 40, GuiManager.item(Material.PAPER, "&7Создать заказ", "&f/clan market order <материал> <кол-во> <цена за шт>", "&7Нужно право управления казной"), null);
        gui.set(g, 36, GuiManager.item(Material.ARROW, "&e← Рынок"), e -> openMarket(p, 0));
        p.openInventory(g.inv);
    }

    // ---------- новогодняя косметика ----------
    public void openNewYear(Player p) {
        Clan c = gui.clanOf(p);
        if (c == null) return;
        var ny = plugin.newYear();
        boolean can = plugin.clans().hasPermission(p.getUniqueId(), "manage_cosmetics");
        GuiManager.ClanGui g = gui.create(4, "&8Новый год");
        if (!ny.isOpen()) {
            gui.set(g, 13, GuiManager.item(Material.BARRIER, "&cНовогодняя косметика закрыта", "&7Администратор откроет её к следующему празднику."), null);
            gui.back(g, 31, p);
            p.openInventory(g.inv);
            return;
        }
        Material[] icons = {Material.SPRUCE_SAPLING, Material.SNOW_BLOCK, Material.RED_CONCRETE};
        int i = 0;
        for (String type : ru.diamondsmp.clans.manager.NewYearManager.TYPES) {
            final String t = type;
            gui.set(g, 10 + i * 2, GuiManager.item(icons[i], "&a" + ny.structName(type),
                    "&7Построено: &f" + ny.countOf(c.id, type) + "&7/&f" + ny.maxPer(type),
                    "&7Цена: &6" + ny.cost(type) + " " + plugin.bank().currency() + " &7(из казны)",
                    can ? "&eЛКМ — построить на вашем месте" : "&8Нужно право управления косметикой",
                    can ? "&7Убрать ближайшую: &f/clan newyear remove" : ""),
                    can ? e -> {
                        var r = ny.place(p, t);
                        if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                        openNewYear(p);
                    } : null);
            i++;
        }
        String cur = ny.effectOf(p.getUniqueId());
        int j = 0;
        for (String ef : ru.diamondsmp.clans.manager.NewYearManager.EFFECTS) {
            final String id = ef;
            gui.set(g, 19 + j++, GuiManager.item(Material.FIREWORK_STAR, (id.equals(cur) ? "&a" : "&f") + "Эффект: " + ny.effectName(id),
                    "&7Объёмные частицы вокруг вас", "&eНажмите, чтобы включить"), e -> {
                        var r = ny.setEffect(p, id);
                        if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                        openNewYear(p);
                    });
        }
        gui.set(g, 22, GuiManager.item(Material.BARRIER, "&cВыключить эффект"), e -> { ny.setEffect(p, "off"); openNewYear(p); });
        gui.set(g, 28, GuiManager.item(Material.DIAMOND_HELMET, "&d3D головные уборы", "&7Получайте в адвент-календаре"), e -> openHats(p));
        gui.set(g, 25, GuiManager.item(Material.COOKIE, "&6Подарки клана", "&7Откройте подарок своего клана (ПКМ по нему):", "&7раз в сутки получите пряники"), null);
        gui.back(g, 31, p);
        p.openInventory(g.inv);
    }

    // ---------- адвент-календарь ----------
    public void openAdvent(Player p) {
        gui.ctx(p);
        var ad = plugin.advent();
        if (!plugin.newYear().isOpen() || !ad.seasonActive()) {
            GuiManager.ClanGui g = gui.create(3, "&8Адвент-календарь");
            gui.set(g, 13, GuiManager.item(Material.BARRIER, "&cАдвент-календарь закрыт",
                    "&7Сезон: &f" + ad.startDate().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM")) + " — " + ad.endDate().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM"))), null);
            p.openInventory(g.inv);
            return;
        }
        GuiManager.ClanGui g = gui.create(6, "&8Адвент-календарь &7(день " + ad.currentDay() + ")");
        int[][] rows = {{10, 11, 12, 13, 14, 15, 16}, {19, 20, 21, 22, 23, 24, 25}, {28, 29, 30, 31, 32, 33, 34}, {37, 38, 39, 40, 41, 42, 43}};
        int day = 1;
        java.time.format.DateTimeFormatter df = java.time.format.DateTimeFormatter.ofPattern("dd.MM");
        for (int[] row : rows) {
            for (int slot : row) {
                if (day > ad.totalDays()) break;
                final int d = day++;
                var st = ad.state(p.getUniqueId(), d);
                Material icon;
                String title;
                String hint;
                switch (st) {
                    case CLAIMED -> { icon = Material.LIME_DYE; title = "&a✔ День " + d; hint = "&7Награда получена"; }
                    case TODAY -> { icon = Material.GOLD_BLOCK; title = "&6&lДень " + d + " — СЕГОДНЯ!"; hint = "&eНажмите, чтобы открыть"; }
                    case PAST -> { icon = Material.CHEST; title = "&eДень " + d + " — пропущен"; hint = "&eНажмите, чтобы открыть сейчас"; }
                    default -> { icon = Material.GRAY_DYE; title = "&7День " + d; hint = "&8Откроется " + ad.dateOf(d).format(df); }
                }
                gui.set(g, slot, GuiManager.item(icon, title, "&7Награда: &f" + ad.describe(d), hint), e -> {
                    var r = ad.claim(p, d);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                    openAdvent(p);
                });
            }
        }
        gui.set(g, 49, GuiManager.item(Material.SPRUCE_SAPLING, "&aС наступающим!", "&7Открывайте по дверце в день", "&7Уборы: &f/clan hat"), null);
        p.openInventory(g.inv);
    }

    // ---------- головные уборы ----------
    public void openHats(Player p) {
        gui.ctx(p);
        var hm = plugin.hats();
        GuiManager.ClanGui g = gui.create(4, "&8Головные уборы (3D)");
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
        String cur = hm.equippedOf(p.getUniqueId());
        int i = 0;
        for (var h : hm.all()) {
            if (i >= slots.length) break;
            boolean own = hm.owns(p.getUniqueId(), h.id());
            boolean avail = hm.available(h);
            final String id = h.id();
            List<String> lore = new ArrayList<>();
            lore.add(h.seasonal() ? "&7Тип: &fновогодний" : "&7Тип: &bэксклюзив");
            if (!own) lore.add("&cНе получено. &7Как получить: &f" + h.how());
            else if (id.equals(cur)) lore.add("&aНадето — нажмите, чтобы снять");
            else if (!avail) lore.add("&cСейчас закрыто администратором");
            else lore.add("&eНажмите, чтобы надеть");
            gui.set(g, slots[i++], GuiManager.item(own ? h.icon() : Material.GRAY_DYE, (id.equals(cur) ? "&a" : own ? "&f" : "&8") + h.name(), lore.toArray(new String[0])),
                    own ? e -> {
                        if (id.equals(hm.equippedOf(p.getUniqueId()))) { hm.unequip(p, true); plugin.messages().send(p, "hat-removed"); }
                        else { var r = hm.equip(p, id); if (!r.success()) plugin.messages().send(p, r.key(), r.args()); }
                        openHats(p);
                    } : null);
        }
        gui.set(g, 31, GuiManager.item(Material.BARRIER, "&cСнять головной убор"), e -> { hm.unequip(p, true); plugin.messages().send(p, "hat-removed"); openHats(p); });
        gui.set(g, 27, GuiManager.item(Material.ARROW, "&eЗакрыть"), e -> p.closeInventory());
        p.openInventory(g.inv);
    }
}
