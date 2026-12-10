package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ExtraRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Клановый рынок: участники выставляют предметы за валюту, другие участники клана покупают.
 * Предмет изымается у продавца в момент выставления и хранится в БД; покупка атомарна в главном потоке
 * (предложение удаляется из памяти до выдачи предмета), поэтому дублирование исключено.
 */
public final class ClanMarketManager {
    public record Order(int id, int clanId, Material material, int remaining, long unit, UUID by, long createdAt) {}

    public record Offer(int id, int clanId, UUID seller, String sellerName, ItemStack item, long price, long createdAt) {}

    private static final long DAY = 86_400_000L;
    private final DiamondClans plugin;
    private final Map<Integer, Offer> offers = new ConcurrentHashMap<>();
    private final Map<UUID, long[]> purchases = new HashMap<>(); // [windowStart, spent]
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, Order> orders = new ConcurrentHashMap<>();
    private final AtomicInteger nextOrderId = new AtomicInteger(1);

    public ClanMarketManager(DiamondClans plugin) { this.plugin = plugin; }

    public void init() throws Exception {
        for (ExtraRepository.OfferRow r : plugin.extra().loadOffers()) {
            try {
                ItemStack it = ItemStack.deserializeBytes(Base64.getDecoder().decode(r.item()));
                offers.put(r.id(), new Offer(r.id(), r.clanId(), UUID.fromString(r.seller()), r.sellerName(), it, r.price(), r.createdAt()));
                nextId.accumulateAndGet(r.id() + 1, Math::max);
            } catch (Exception e) {
                plugin.getLogger().warning("Не удалось загрузить предложение рынка #" + r.id() + ": " + e);
            }
        }
    }

    public void initOrders() throws Exception {
        for (ExtraRepository.OrderRow r : plugin.extra().loadOrders()) {
            Material m = Material.matchMaterial(r.material());
            if (m == null || plugin.clans().getClan(r.clanId()) == null) continue;
            orders.put(r.id(), new Order(r.id(), r.clanId(), m, r.remaining(), r.unit(), UUID.fromString(r.createdBy()), r.createdAt()));
            nextOrderId.accumulateAndGet(r.id() + 1, Math::max);
        }
    }

    public void onClanDisband(Clan c) {
        for (Order o : ordersOf(c.id)) {
            orders.remove(o.id());
            plugin.extra().deleteOrder(o.id());
        }
    }

    public List<Order> ordersOf(int clanId) {
        return orders.values().stream().filter(o -> o.clanId() == clanId).sorted(Comparator.comparingInt(Order::id)).collect(Collectors.toList());
    }

    private void persist(Order o) {
        plugin.extra().saveOrder(new ExtraRepository.OrderRow(o.id(), o.clanId(), o.material().name(), o.remaining(), o.unit(), o.by().toString(), o.createdAt()));
    }

    /** Заказ: казна резервирует amount*unit и покупает материал у участников. */
    public Result createOrder(Player p, Material m, long amount, long unit) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_treasury")) return Result.fail("no-permission");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null) return Result.fail("not-in-clan");
        long maxAmount = plugin.getConfig().getLong("market.max-order-amount", 4096);
        long maxPrice = plugin.getConfig().getLong("market.max-price", 100_000_000L);
        if (m == null || m.isAir() || !m.isItem() || plugin.getConfig().getStringList("market.blacklist").contains(m.name())
                || amount < 1 || amount > maxAmount || unit < 1 || unit > maxPrice)
            return Result.fail("order-bad", "maxamount", String.valueOf(maxAmount));
        int maxOrders = plugin.getConfig().getInt("market.max-orders-per-clan", 5);
        if (ordersOf(c.id).size() >= maxOrders) return Result.fail("order-limit", "max", String.valueOf(maxOrders));
        long total;
        try { total = Math.multiplyExact(amount, unit); } catch (ArithmeticException e) { return Result.fail("order-bad", "maxamount", String.valueOf(maxAmount)); }
        if (c.balance < total) return Result.fail("order-funds", "total", String.valueOf(total), "balance", String.valueOf(c.balance));
        c.balance -= total; // резерв
        plugin.clans().repo().saveClan(c);
        Order o = new Order(nextOrderId.getAndIncrement(), c.id, m, (int) amount, unit, p.getUniqueId(), System.currentTimeMillis());
        orders.put(o.id(), o);
        persist(o);
        plugin.clans().repo().addTransaction(c.id, p.getUniqueId(), p.getName(), "ORDER", total, c.balance);
        plugin.messages().send(p, "order-created", "amount", String.valueOf(amount), "item", m.name(), "unit", String.valueOf(unit),
                "total", String.valueOf(total), "id", String.valueOf(o.id()));
        return Result.ok();
    }

    /** Продажа предметов казне по заказу. wanted <= 0 — продать всё возможное. */
    public Result fillOrder(Player p, int id, int wanted) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        Order o = orders.get(id);
        if (o == null || o.clanId() != me.clanId) return Result.fail("order-not-found");
        var inv = p.getInventory();
        ItemStack[] contents = inv.getStorageContents();
        int available = 0;
        for (ItemStack it : contents) if (it != null && it.getType() == o.material() && !it.hasItemMeta()) available += it.getAmount();
        int take = Math.min(o.remaining(), wanted > 0 ? Math.min(wanted, available) : available);
        if (take <= 0) return Result.fail("order-none");
        long payout;
        try { payout = Math.multiplyExact((long) take, o.unit()); } catch (ArithmeticException e) { return Result.fail("bank-overflow"); }
        if (orders.get(id) != o) return Result.fail("order-not-found"); // заказ изменился
        if (!plugin.economy().deposit(p.getUniqueId(), payout)) return Result.fail("bank-overflow");
        int left = take;
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack it = contents[i];
            if (it == null || it.getType() != o.material() || it.hasItemMeta()) continue;
            int t = Math.min(left, it.getAmount());
            if (t >= it.getAmount()) contents[i] = null; else it.setAmount(it.getAmount() - t);
            left -= t;
        }
        inv.setStorageContents(contents);
        int remaining = o.remaining() - take;
        if (remaining <= 0) {
            orders.remove(id);
            plugin.extra().deleteOrder(id);
        } else {
            Order n = new Order(o.id(), o.clanId(), o.material(), remaining, o.unit(), o.by(), o.createdAt());
            orders.put(id, n);
            persist(n);
        }
        plugin.extra().addMarketTx(o.clanId(), "Казна", p.getName(), take + "x " + o.material().name(), payout, 0);
        plugin.messages().send(p, "order-filled", "amount", String.valueOf(take), "item", o.material().name(), "total", String.valueOf(payout),
                "left", String.valueOf(Math.max(0, remaining)));
        return Result.ok();
    }

    public Result cancelOrder(Player p, int id) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_treasury")) return Result.fail("no-permission");
        Order o = orders.get(id);
        if (o == null || o.clanId() != me.clanId) return Result.fail("order-not-found");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null || orders.remove(id) == null) return Result.fail("order-not-found");
        long refund = o.remaining() * o.unit();
        c.balance = Math.min(plugin.bank().capacity(c), c.balance + refund);
        plugin.clans().repo().saveClan(c);
        plugin.extra().deleteOrder(id);
        plugin.messages().send(p, "order-cancelled", "id", String.valueOf(id), "refund", String.valueOf(refund));
        return Result.ok();
    }

    public List<Offer> offersOf(int clanId) {
        return offers.values().stream().filter(o -> o.clanId() == clanId)
                .sorted(Comparator.comparingInt(Offer::id).reversed()).collect(Collectors.toList());
    }

    public boolean hasOffers(UUID seller) {
        for (Offer o : offers.values()) if (o.seller().equals(seller)) return true;
        return false;
    }

    public boolean clanHasOffers(int clanId) {
        for (Offer o : offers.values()) if (o.clanId() == clanId) return true;
        return false;
    }

    public int feePercent(Clan c) {
        int base = plugin.getConfig().getInt("market.base-fee-percent", 5);
        return (int) Math.max(0, base - plugin.upgrades().effect(c, "market-fee-reduction"));
    }

    public Result sell(Player p, long price) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (plugin.roles().get(me.roleId).priority() < plugin.getConfig().getInt("market.min-role-priority", 20)) return Result.fail("market-not-allowed");
        long min = plugin.getConfig().getLong("market.min-price", 1), max = plugin.getConfig().getLong("market.max-price", 100_000_000L);
        if (price < min || price > max) return Result.fail("market-bad-price", "min", String.valueOf(min), "max", String.valueOf(max));
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) return Result.fail("market-no-item");
        if (plugin.getConfig().getStringList("market.blacklist").contains(hand.getType().name())) return Result.fail("market-blacklisted");
        int maxOffers = plugin.getConfig().getInt("market.max-offers-per-member", 5);
        long mine = offers.values().stream().filter(o -> o.seller().equals(p.getUniqueId())).count();
        if (mine >= maxOffers) return Result.fail("market-limit", "max", String.valueOf(maxOffers));

        ItemStack stored = hand.clone();
        p.getInventory().setItemInMainHand(null); // изъятие до создания предложения
        Offer o = new Offer(nextId.getAndIncrement(), me.clanId, p.getUniqueId(), p.getName(), stored, price, System.currentTimeMillis());
        offers.put(o.id(), o);
        plugin.extra().saveOffer(new ExtraRepository.OfferRow(o.id(), o.clanId(), o.seller().toString(), o.sellerName(),
                Base64.getEncoder().encodeToString(stored.serializeAsBytes()), price, o.createdAt()));
        plugin.messages().send(p, "market-listed", "price", String.valueOf(price));
        return Result.ok();
    }

    public Result buy(Player p, int offerId) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        Offer o = offers.get(offerId);
        if (o == null || o.clanId() != me.clanId) return Result.fail("market-not-found");
        if (o.seller().equals(p.getUniqueId())) return Result.fail("market-own");
        Clan clan = plugin.clans().getClan(me.clanId);
        if (clan == null) return Result.fail("not-in-clan");
        if (p.getInventory().firstEmpty() == -1) return Result.fail("market-inv-full");

        long now = System.currentTimeMillis();
        long limit = plugin.getConfig().getLong("market.daily-purchase-limit", 0);
        long[] w = purchases.computeIfAbsent(p.getUniqueId(), k -> new long[]{now, 0});
        if (now - w[0] > DAY) { w[0] = now; w[1] = 0; }
        if (limit > 0 && w[1] + o.price() > limit)
            return Result.fail("market-daily-limit", "limit", String.valueOf(limit), "used", String.valueOf(w[1]));
        if (plugin.economy().balance(p.getUniqueId()) < o.price())
            return Result.fail("not-enough-money", "cost", String.valueOf(o.price()), "currency", plugin.getConfig().getString("economy.currency-name", ""));

        if (offers.remove(offerId) == null) return Result.fail("market-not-found"); // защита от двойной покупки
        if (!plugin.economy().withdraw(p.getUniqueId(), o.price())) { offers.put(offerId, o); return Result.fail("not-enough-money", "cost", String.valueOf(o.price()), "currency", ""); }
        long fee = o.price() * feePercent(clan) / 100;
        long payout = o.price() - fee;
        if (!plugin.economy().deposit(o.seller(), payout)) { // переполнение баланса продавца: откат
            plugin.economy().deposit(p.getUniqueId(), o.price());
            offers.put(offerId, o);
            return Result.fail("bank-overflow");
        }
        if (fee > 0) {
            clan.balance = Math.min(plugin.bank().capacity(clan), clan.balance + fee);
            plugin.clans().repo().saveClan(clan);
        }
        w[1] += o.price();
        Map<Integer, ItemStack> left = p.getInventory().addItem(o.item().clone());
        for (ItemStack rest : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
        plugin.extra().deleteOffer(offerId);
        String desc = o.item().getAmount() + "x " + o.item().getType().name();
        plugin.extra().addMarketTx(clan.id, p.getName(), o.sellerName(), desc, o.price(), fee);
        plugin.messages().send(p, "market-bought", "price", String.valueOf(o.price()), "fee", String.valueOf(fee));
        Player seller = Bukkit.getPlayer(o.seller());
        if (seller != null) plugin.messages().send(seller, "market-sold", "buyer", p.getName(), "amount", String.valueOf(payout));
        return Result.ok();
    }

    public Result cancel(Player p, int offerId) {
        Offer o = offers.get(offerId);
        if (o == null) return Result.fail("market-not-found");
        if (!o.seller().equals(p.getUniqueId())) return Result.fail("no-permission");
        if (p.getInventory().firstEmpty() == -1) return Result.fail("market-inv-full");
        if (offers.remove(offerId) == null) return Result.fail("market-not-found");
        p.getInventory().addItem(o.item().clone());
        plugin.extra().deleteOffer(offerId);
        plugin.messages().send(p, "market-cancelled");
        return Result.ok();
    }
}
