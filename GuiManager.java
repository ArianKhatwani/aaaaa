package ru.diamondsmp.clans.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;
import ru.diamondsmp.clans.model.Role;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;

/** Inventory-GUI. Все клики в наших меню отменяются (защита от дюпа и обхода GUI). */
public final class GuiManager implements Listener {
    public static final class ClanGui implements InventoryHolder {
        Inventory inv;
        final Map<Integer, Consumer<InventoryClickEvent>> actions = new HashMap<>();
        @Override public Inventory getInventory() { return inv; }
    }

    private final DiamondClans plugin;
    private final ExtraMenus extra;
    /** Клан последнего открывшего меню игрока (для оформления); всё выполняется в главном потоке. */
    private Clan ctxClan;

    public GuiManager(DiamondClans plugin) { this.plugin = plugin; this.extra = new ExtraMenus(plugin, this); }

    public ExtraMenus extra() { return extra; }

    /** Оформление меню по клану игрока (для меню без обязательного клана). */
    void ctx(Player p) { ctxClan = plugin.clans().getClanOf(p.getUniqueId()); }

    // ---------- утилиты ----------
    private static Component c(String s) {
        return Messages.color(s).decoration(TextDecoration.ITALIC, false);
    }

    static ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c(name));
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(c(s));
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    ClanGui create(int rows, String title) {
        ClanGui g = new ClanGui();
        g.inv = Bukkit.createInventory(g, rows * 9, c(title));
        ItemStack filler = item(ctxClan != null ? plugin.cosmetics().filler(ctxClan) : Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < rows * 9; i++) g.inv.setItem(i, filler);
        return g;
    }

    void set(ClanGui g, int slot, ItemStack it, Consumer<InventoryClickEvent> action) {
        g.inv.setItem(slot, it);
        if (action != null) g.actions.put(slot, action);
    }

    void back(ClanGui g, int slot, Player p) {
        set(g, slot, item(Material.ARROW, "&e← Назад", "&7В главное меню"), e -> openMain(p));
    }

    Clan clanOf(Player p) {
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        if (c == null) {
            p.closeInventory();
            plugin.messages().send(p, "not-in-clan");
        }
        ctxClan = c;
        return c;
    }

    // ---------- меню ----------
    public void openMain(Player p) {
        Clan clan = clanOf(p);
        if (clan == null) return;
        ClanGui g = create(5, "&8Клан: &b" + clan.name);
        set(g, 10, item(Material.BOOK, "&bИнформация о клане", "&7Название, уровень, статистика"), e -> openInfo(p));
        set(g, 11, item(Material.PLAYER_HEAD, "&aУчастники", "&7Список и управление ролями"), e -> openMembers(p));
        set(g, 12, item(Material.EXPERIENCE_BOTTLE, "&eУровень и опыт", "&7Прогресс клана"), e -> openLevel(p));
        set(g, 13, item(Material.NETHER_STAR, "&dДрево развития", "&7Очки развития: &b" + clan.points), e -> openUpgrades(p, null));
        set(g, 14, item(Material.COOKIE, "&6Казна (пряники)", "&7Баланс: &6" + clan.balance + " " + plugin.bank().currency()), e -> openBank(p));
        set(g, 15, item(Material.WRITABLE_BOOK, "&fЗадания", "&7Ежедневные, еженедельные, сезонные"), e -> extra.openQuests(p));
        set(g, 16, item(Material.WHITE_BANNER, "&cТерритории", "&7Захват и удержание"), e -> extra.openTerritories(p));
        set(g, 19, item(Material.IRON_SWORD, "&cВойны", "&7Текущая война и история"), e -> extra.openWars(p));
        set(g, 20, item(Material.LEAD, "&9Дипломатия", "&7Союзники и враги"), e -> extra.openDiplomacy(p));
        set(g, 21, item(Material.GOLDEN_APPLE, "&6Достижения", "&7Получено: &f" + clan.achievements.size()), e -> extra.openAchievements(p));
        set(g, 22, item(Material.CLOCK, "&7История клана", "&7События клана"), e -> extra.openHistory(p, 0));
        set(g, 23, item(Material.GOLDEN_HELMET, "&6Рейтинги", "&7ТОП-10 по категориям"), e -> extra.openRankings(p, null));
        set(g, 24, item(Material.EMERALD, "&aКлановый рынок", "&7Предложения участников"), e -> extra.openMarket(p, 0));
        set(g, 25, item(Material.PAINTING, "&dКосметика", "&7Эмблема, эффекты, оформление"), e -> extra.openCosmetics(p));
        set(g, 32, item(Material.BLAST_FURNACE, "&6Предприятия", "&7Доход для казны клана"), e -> extra.openEnterprises(p));
        set(g, 31, item(Material.NAME_TAG, "&bРоли и права", "&7Просмотр ролей, редактор (лидер)"), e -> extra.openRoles(p));
        set(g, 40, item(Material.BARRIER, "&cЗакрыть"), e -> p.closeInventory());
        p.openInventory(g.inv);
    }

    public void openInfo(Player p) {
        Clan c = clanOf(p);
        if (c == null) return;
        ClanGui g = create(3, "&8Информация: &b" + c.name);
        String date = new SimpleDateFormat("dd.MM.yyyy").format(new Date(c.createdAt));
        set(g, 13, item(plugin.cosmetics().emblem(c), "&b" + c.name + " &8[" + c.color + c.tag + "&8]",
                "&7Лидер: &f" + plugin.clans().leaderName(c),
                "&7Уровень: &f" + c.level + "&7/" + plugin.levels().maxLevel(),
                "&7Опыт: &f" + c.exp + (c.level >= plugin.levels().maxLevel() ? "" : "&7/&f" + plugin.levels().requiredExp(c.level)),
                "&7Участников: &f" + plugin.clans().membersOf(c).size() + "&7/&f" + plugin.levels().memberLimit(c),
                "&7Победы: &a" + c.wins + " &7Поражения: &c" + c.losses,
                "&7Убийства: &f" + c.kills,
                "&7Баланс казны: &6" + c.balance,
                "&7Территорий: &f" + plugin.territories().countOwned(c.id),
                "&7Рейтинг: &f#" + plugin.placeholders().rankOf(c),
                "&7Создан: &f" + date,
                "&7Описание: &f" + (c.description.isEmpty() ? "—" : c.description)), null);
        back(g, 22, p);
        p.openInventory(g.inv);
    }

    public void openLevel(Player p) {
        Clan c = clanOf(p);
        if (c == null) return;
        ClanGui g = create(3, "&8Уровень клана");
        boolean max = c.level >= plugin.levels().maxLevel();
        set(g, 13, item(Material.EXPERIENCE_BOTTLE, "&eУровень " + c.level,
                "&7Прогресс: " + plugin.levels().progressBar(c, 20),
                "&7Опыт: &f" + c.exp + (max ? " &6(максимум)" : "&7/&f" + plugin.levels().requiredExp(c.level)),
                "&7Всего накоплено: &f" + c.totalExp,
                "&7Очки развития: &b" + c.points), null);
        back(g, 22, p);
        p.openInventory(g.inv);
    }

    public void openTop(Player p) {
        ClanGui g = create(3, "&8ТОП кланов по уровню");
        int[] slots = {9, 10, 11, 12, 13, 14, 15, 16, 17, 4};
        List<Clan> top = plugin.clans().topByLevel(10);
        for (int i = 0; i < top.size(); i++) {
            Clan c = top.get(i);
            set(g, i < 9 ? slots[i] : slots[9],
                    item(i == 0 ? Material.GOLD_BLOCK : i < 3 ? Material.IRON_BLOCK : Material.COAL_BLOCK,
                            "&f#" + (i + 1) + " &b" + c.name + " &8[" + c.color + c.tag + "&8]",
                            "&7Уровень: &f" + c.level, "&7Всего опыта: &f" + c.totalExp), null);
        }
        back(g, 22, p);
        p.openInventory(g.inv);
    }

    public void openMembers(Player p) {
        Clan c = clanOf(p);
        if (c == null) return;
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        boolean canRoles = plugin.roles().has(me, "manage_roles");
        boolean canKick = plugin.roles().has(me, "kick");
        ClanGui g = create(6, "&8Участники: &b" + c.name);
        List<ClanMember> list = plugin.clans().membersOf(c);
        for (int i = 0; i < list.size() && i < 45; i++) {
            ClanMember m = list.get(i);
            Role r = plugin.roles().get(m.roleId);
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            sm.setOwningPlayer(Bukkit.getOfflinePlayer(m.uuid));
            sm.displayName(c(r.color() + m.name));
            List<Component> lore = new ArrayList<>();
            lore.add(c("&7Роль: " + r.color() + r.name()));
            lore.add(c(Bukkit.getPlayer(m.uuid) != null ? "&aОнлайн" : "&8Оффлайн"));
            if (canRoles) { lore.add(c("&eЛКМ &7— повысить")); lore.add(c("&eПКМ &7— понизить")); }
            if (canKick) lore.add(c("&cShift+ПКМ &7— исключить"));
            sm.lore(lore);
            head.setItemMeta(sm);
            set(g, i, head, e -> handleMemberClick(p, e, m.uuid));
        }
        back(g, 49, p);
        p.openInventory(g.inv);
    }

    private void handleMemberClick(Player p, InventoryClickEvent e, UUID targetId) {
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        ClanMember actor = plugin.clans().getMember(p.getUniqueId());
        ClanMember target = plugin.clans().getMember(targetId);
        if (c == null || actor == null || target == null || target.clanId != c.id) { openMembers(p); return; }
        if (target.uuid.equals(p.getUniqueId())) { plugin.messages().send(p, "cannot-self"); return; }
        int actorPrio = plugin.roles().get(actor.roleId).priority();
        int targetPrio = plugin.roles().get(target.roleId).priority();
        if (target.uuid.equals(c.leader) || actorPrio <= targetPrio) { plugin.messages().send(p, "cannot-target"); return; }

        ClickType ct = e.getClick();
        if (ct == ClickType.SHIFT_RIGHT && plugin.roles().has(actor, "kick")) {
            if (plugin.market().hasOffers(target.uuid)) { plugin.messages().send(p, "market-has-offers"); return; }
            plugin.clans().removeMember(target.uuid, "{player} исключён игроком " + p.getName());
            Player tp = Bukkit.getPlayer(target.uuid);
            if (tp != null) plugin.messages().send(tp, "kicked", "name", c.name);
            plugin.messages().send(p, "kick-done", "player", target.name);
        } else if ((ct == ClickType.LEFT || ct == ClickType.RIGHT) && plugin.roles().has(actor, "manage_roles")) {
            Role next = plugin.roles().next(c.id, target.roleId, ct == ClickType.LEFT);
            if (next == null || next.priority() >= actorPrio) { plugin.messages().send(p, "cannot-target"); return; }
            Result r = plugin.clans().setRole(c, target, next.id());
            if (r.success()) plugin.messages().send(p, "role-set", "player", target.name, "role", next.color() + next.name());
        }
        openMembers(p);
    }

    // ---------- казна ----------
    private static final long[] PRESETS = {1_000L, 10_000L, 100_000L};

    public void openBank(Player p) {
        Clan c = clanOf(p);
        if (c == null) return;
        plugin.bank().loadHistory(c, list -> {
            if (!p.isOnline()) return;
            Clan cl = plugin.clans().getClanOf(p.getUniqueId());
            ClanMember me = plugin.clans().getMember(p.getUniqueId());
            if (cl == null || me == null) return;
            ClanGui g = create(5, "&8Казна: &6" + cl.name);
            String cur = plugin.bank().currency();
            set(g, 4, item(Material.GOLD_BLOCK, "&6Казна клана",
                    "&7Баланс: &6" + cl.balance + " " + cur,
                    "&7Вместимость: &f" + plugin.bank().capacity(cl),
                    "&7Ваш баланс: &f" + plugin.economy().balance(p.getUniqueId()) + " " + cur), null);
            boolean canWithdraw = plugin.roles().has(me, "manage_treasury");
            for (int i = 0; i < PRESETS.length; i++) {
                final long amount = PRESETS[i];
                set(g, 19 + i, item(Material.LIME_DYE, "&aВнести " + amount, "&7Нажмите, чтобы внести в казну"), e -> {
                    Result r = plugin.bank().deposit(p, amount);
                    if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                    openBank(p);
                });
                if (canWithdraw) {
                    set(g, 23 + i, item(Material.RED_DYE, "&cСнять " + amount, "&7Нажмите, чтобы снять из казны"), e -> {
                        Result r = plugin.bank().withdraw(p, amount);
                        if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                        openBank(p);
                    });
                }
            }
            List<String> lore = new ArrayList<>();
            SimpleDateFormat df = new SimpleDateFormat("dd.MM HH:mm");
            for (var t : list) {
                lore.add("&7" + df.format(new Date(t.ts())) + " &f" + t.player() + (t.type().equals("DEPOSIT") ? " &a+" : " &c-") + t.amount());
            }
            if (lore.isEmpty()) lore.add("&8Операций пока нет");
            set(g, 31, item(Material.WRITABLE_BOOK, "&eИстория операций", lore.toArray(new String[0])), null);
            back(g, 40, p);
            p.openInventory(g.inv);
        });
    }

    // ---------- древо развития ----------
    private static final int[] UPGRADE_SLOTS = {19, 21, 23, 25, 28, 30, 32, 34};

    public void openUpgrades(Player p, String categoryId) {
        Clan c = clanOf(p);
        if (c == null) return;
        var um = plugin.upgrades();
        List<ru.diamondsmp.clans.manager.ClanUpgradeManager.Category> cats = new ArrayList<>(um.categories());
        if (cats.isEmpty()) return;
        var selected = categoryId != null ? um.category(categoryId) : null;
        if (selected == null || !um.categoryUnlocked(c, selected)) selected = cats.get(0);
        final var sel = selected;
        ClanGui g = create(6, "&8Древо развития");
        for (int i = 0; i < cats.size() && i < 7; i++) {
            var cat = cats.get(i);
            boolean unlocked = um.categoryUnlocked(c, cat);
            Material icon = unlocked ? cat.icon() : Material.BARRIER;
            String state = unlocked ? (cat.id().equals(sel.id()) ? "&aВыбрана" : "&7Нажмите, чтобы открыть") : "&cОткроется на уровне клана " + cat.minClanLevel();
            set(g, 1 + i, item(icon, cat.name(), state), unlocked ? e -> openUpgrades(p, cat.id()) : e -> plugin.messages().send(p, "upgrade-category-locked", "level", String.valueOf(cat.minClanLevel())));
        }
        List<ru.diamondsmp.clans.manager.ClanUpgradeManager.Def> list = um.defsOf(sel.id());
        for (int i = 0; i < list.size() && i < UPGRADE_SLOTS.length; i++) {
            var d = list.get(i);
            int cur = um.level(c, d.id());
            boolean max = cur >= d.maxLevel();
            List<String> lore = new ArrayList<>();
            lore.add("&7" + d.description().replace("{value}", fmt(d.values()[Math.max(0, max ? cur - 1 : cur)])));
            lore.add("&7Уровень: &f" + cur + "&7/&f" + d.maxLevel());
            if (cur > 0) lore.add("&7Сейчас: &a" + d.description().replace("{value}", fmt(d.values()[cur - 1])));
            if (max) {
                lore.add("&6Максимальный уровень");
            } else {
                lore.add("&7Цена: &b" + d.costs()[cur] + " очк. &7(у вас " + c.points + ")");
                int reqLvl = d.requiredClanLevel()[cur];
                if (reqLvl > 0) lore.add((c.level >= reqLvl ? "&a✔" : "&c✘") + " &7Уровень клана: " + reqLvl);
                if (d.reqUpgrade() != null) {
                    var r = um.def(d.reqUpgrade());
                    lore.add((um.level(c, d.reqUpgrade()) >= d.reqUpgradeLevel() ? "&a✔" : "&c✘") + " &7" + (r != null ? r.name() : d.reqUpgrade()) + " ур. " + d.reqUpgradeLevel());
                }
                lore.add("&eНажмите, чтобы улучшить");
            }
            set(g, UPGRADE_SLOTS[i], item(d.icon(), d.name(), lore.toArray(new String[0])), e -> {
                Result r = um.buy(p, d.id());
                if (!r.success()) plugin.messages().send(p, r.key(), r.args());
                openUpgrades(p, sel.id());
            });
        }
        set(g, 49, item(Material.EXPERIENCE_BOTTLE, "&bОчки развития: &f" + c.points, "&7Получаются за повышение уровня клана"), null);
        back(g, 45, p);
        p.openInventory(g.inv);
    }

    private static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    // ---------- защита ----------
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof ClanGui g)) return;
        e.setCancelled(true); // включая shift-click, hotbar-swap, double-click и т.д.
        if (e.getClickedInventory() == null || !e.getClickedInventory().equals(e.getView().getTopInventory())) return;
        Consumer<InventoryClickEvent> a = g.actions.get(e.getSlot());
        if (a != null) Bukkit.getScheduler().runTask(plugin, () -> a.accept(e));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof ClanGui) e.setCancelled(true);
    }
}
