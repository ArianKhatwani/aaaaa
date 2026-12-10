package ru.diamondsmp.clans.manager;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.db.ClanRepository;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Result;
import ru.diamondsmp.clans.model.Tx;

import java.util.*;
import java.util.function.Consumer;

/**
 * Казна клана. Все операции выполняются атомарно в главном потоке:
 * сначала проверки, затем перевод между счётом игрока и казной (откат при сбое), затем запись в журнал.
 */
public final class ClanBankManager {
    private static final long DAY = 86_400_000L;
    private final DiamondClans plugin;
    private final Map<UUID, Deque<long[]>> withdrawals = new HashMap<>(); // [ts, amount]
    private final Map<Integer, long[]> expWindow = new HashMap<>();       // [windowStart, expGained]

    public ClanBankManager(DiamondClans plugin) { this.plugin = plugin; }

    public void loadState() throws Exception {
        withdrawals.clear();
        for (ClanRepository.Withdrawal w : plugin.clans().repo().loadWithdrawalsSince(System.currentTimeMillis() - DAY)) {
            withdrawals.computeIfAbsent(w.uuid(), k -> new ArrayDeque<>()).addLast(new long[]{w.ts(), w.amount()});
        }
    }

    public String currency() { return plugin.getConfig().getString("economy.currency-name", ""); }

    public long capacity(Clan c) {
        long base = plugin.getConfig().getLong("bank.base-capacity", 100_000);
        return base + (long) plugin.upgrades().effect(c, "bank-capacity");
    }

    public long withdrawnLast24h(UUID u) {
        Deque<long[]> dq = withdrawals.get(u);
        if (dq == null) return 0;
        long now = System.currentTimeMillis();
        while (!dq.isEmpty() && now - dq.peekFirst()[0] > DAY) dq.pollFirst();
        long sum = 0;
        for (long[] w : dq) sum += w[1];
        return sum;
    }

    private Result checkAmount(long amount) {
        long max = plugin.getConfig().getLong("bank.max-single-operation", 1_000_000_000L);
        if (amount <= 0 || amount > max) return Result.fail("invalid-number");
        return Result.ok();
    }

    public Result deposit(Player p, long amount) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null) return Result.fail("not-in-clan");
        Result a = checkAmount(amount);
        if (!a.success()) return a;
        long cap = capacity(c);
        if (c.balance > cap - amount) return Result.fail("bank-capacity-full", "capacity", String.valueOf(cap));
        if (!plugin.economy().withdraw(p.getUniqueId(), amount)) {
            return Result.fail("not-enough-money", "cost", String.valueOf(amount), "currency", currency());
        }
        c.balance += amount; // безопасно: balance + amount <= cap
        plugin.clans().repo().saveClan(c);
        plugin.clans().repo().addTransaction(c.id, p.getUniqueId(), p.getName(), "DEPOSIT", amount, c.balance);
        grantDepositExp(c, amount);
        plugin.quests().progress(c, "DEPOSIT_BANK", null, amount);
        plugin.achievements().check(c);
        checkGoal(c);
        plugin.messages().send(p, "bank-deposited", "amount", String.valueOf(amount), "currency", currency(), "balance", String.valueOf(c.balance));
        return Result.ok();
    }

    public Result withdraw(Player p, long amount) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_treasury")) return Result.fail("no-permission");
        Result a = checkAmount(amount);
        if (!a.success()) return a;
        if (c.balance < amount) return Result.fail("bank-insufficient");
        long limit = plugin.getConfig().getLong("bank.withdraw-daily-limit", 0);
        boolean isLeader = c.leader.equals(p.getUniqueId());
        if (limit > 0 && !isLeader) {
            long used = withdrawnLast24h(p.getUniqueId());
            if (used + amount > limit) return Result.fail("bank-limit", "limit", String.valueOf(limit), "used", String.valueOf(used));
        }
        if (!plugin.economy().deposit(p.getUniqueId(), amount)) return Result.fail("bank-overflow");
        c.balance -= amount;
        plugin.clans().repo().saveClan(c);
        plugin.clans().repo().addTransaction(c.id, p.getUniqueId(), p.getName(), "WITHDRAW", amount, c.balance);
        withdrawals.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>()).addLast(new long[]{System.currentTimeMillis(), amount});
        plugin.messages().send(p, "bank-withdrawn", "amount", String.valueOf(amount), "currency", currency(), "balance", String.valueOf(c.balance));
        return Result.ok();
    }

    private void grantDepositExp(Clan c, long amount) {
        long per = plugin.getConfig().getLong("bank.deposit-exp-per-amount", 0);
        long expPer = plugin.getConfig().getLong("bank.deposit-exp", 0);
        if (per <= 0 || expPer <= 0) return;
        long exp = (amount / per) * expPer;
        long cap = plugin.getConfig().getLong("bank.deposit-exp-daily-cap", 0);
        long now = System.currentTimeMillis();
        long[] w = expWindow.computeIfAbsent(c.id, k -> new long[]{now, 0});
        if (now - w[0] > DAY) { w[0] = now; w[1] = 0; }
        if (cap > 0 && w[1] + exp > cap) exp = Math.max(0, cap - w[1]);
        w[1] += exp;
        if (exp > 0) plugin.levels().addExp(c, exp, "DEPOSIT");
    }

    public void loadHistory(Clan c, Consumer<List<Tx>> callback) {
        int n = plugin.getConfig().getInt("bank.history-size", 10);
        plugin.clans().repo().loadTransactions(c.id, n, callback, r -> Bukkit.getScheduler().runTask(plugin, r));
    }

    public List<Clan> topByBalance(int limit) {
        List<Clan> l = new ArrayList<>(plugin.clans().allClans());
        l.sort(Comparator.comparingLong((Clan c) -> -c.balance));
        return l.size() > limit ? l.subList(0, limit) : l;
    }

    // ---------- клановые сборы ----------
    private void meta(Clan c, String k, String v) {
        if (v == null) { c.meta.remove(k); plugin.extra().deleteMeta(c.id, k); }
        else { c.meta.put(k, v); plugin.extra().saveMeta(c.id, k, v); }
    }

    public long duesAmount(Clan c) { return Long.parseLong(c.meta.getOrDefault("dues_amount", "0")); }
    public boolean duesMandatory(Clan c) { return c.meta.getOrDefault("dues_mandatory", "0").equals("1"); }
    public long duesPeriodHours() { return Math.max(1, plugin.getConfig().getLong("bank.dues-period-hours", 24)); }

    public Result setDues(Player p, long amount, boolean mandatory) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null || !c.leader.equals(p.getUniqueId())) return Result.fail("leader-only");
        long max = plugin.getConfig().getLong("bank.max-dues", 10_000);
        if (amount < 0) return Result.fail("invalid-number");
        if (amount > max) return Result.fail("dues-too-high", "max", String.valueOf(max));
        if (amount == 0) {
            meta(c, "dues_amount", null); meta(c, "dues_mandatory", null); meta(c, "dues_next", null);
            plugin.messages().send(p, "dues-off");
            return Result.ok();
        }
        meta(c, "dues_amount", String.valueOf(amount));
        meta(c, "dues_mandatory", mandatory ? "1" : "0");
        meta(c, "dues_next", String.valueOf(System.currentTimeMillis() + duesPeriodHours() * 3_600_000L));
        plugin.messages().send(p, "dues-set", "amount", String.valueOf(amount), "mode", mandatory ? "обязательный" : "добровольный");
        return Result.ok();
    }

    public Result payDues(Player p) {
        Clan c = plugin.clans().getClanOf(p.getUniqueId());
        if (c == null) return Result.fail("not-in-clan");
        long amount = duesAmount(c);
        if (amount <= 0) return Result.fail("dues-none");
        return deposit(p, amount);
    }

    /** Автосбор обязательных взносов (раз в несколько минут). */
    public void collectDues() {
        long now = System.currentTimeMillis();
        boolean onlineOnly = plugin.getConfig().getBoolean("bank.dues-online-only", true);
        for (Clan c : plugin.clans().allClans()) {
            long amount = duesAmount(c);
            if (amount <= 0 || !duesMandatory(c)) continue;
            long next = Long.parseLong(c.meta.getOrDefault("dues_next", "0"));
            if (now < next) continue;
            meta(c, "dues_next", String.valueOf(now + duesPeriodHours() * 3_600_000L));
            long total = 0;
            int paid = 0, unpaid = 0;
            for (ClanMember m : plugin.clans().membersOf(c)) {
                Player pl = Bukkit.getPlayer(m.uuid);
                if (onlineOnly && pl == null) continue;
                if (c.balance > capacity(c) - amount) { unpaid++; continue; }
                if (!plugin.economy().withdraw(m.uuid, amount)) { unpaid++; continue; }
                c.balance += amount;
                total += amount;
                paid++;
                plugin.clans().repo().addTransaction(c.id, m.uuid, m.name, "DUES", amount, c.balance);
                if (pl != null) plugin.messages().send(pl, "dues-charged", "amount", String.valueOf(amount));
            }
            plugin.clans().repo().saveClan(c);
            ClanMember leader = plugin.clans().getMember(c.leader);
            Player lp = leader == null ? null : Bukkit.getPlayer(leader.uuid);
            if (lp != null) plugin.messages().send(lp, "dues-collected", "total", String.valueOf(total), "paid", String.valueOf(paid), "unpaid", String.valueOf(unpaid));
            checkGoal(c);
        }
    }

    // ---------- финансовые цели ----------
    public Result setGoal(Player p, long amount, String name) {
        ClanMember me = plugin.clans().getMember(p.getUniqueId());
        if (me == null) return Result.fail("not-in-clan");
        if (!plugin.roles().has(me, "manage_treasury")) return Result.fail("no-permission");
        Clan c = plugin.clans().getClan(me.clanId);
        if (c == null) return Result.fail("not-in-clan");
        if (amount <= c.balance || amount > capacity(c)) return Result.fail("goal-bad", "capacity", String.valueOf(capacity(c)));
        meta(c, "goal_amount", String.valueOf(amount));
        meta(c, "goal_name", name.isBlank() ? "Цель казны" : name);
        plugin.messages().send(p, "goal-set", "name", c.meta.get("goal_name"), "amount", String.valueOf(amount));
        return Result.ok();
    }

    public void clearGoal(Clan c) { meta(c, "goal_amount", null); meta(c, "goal_name", null); }

    public void checkGoal(Clan c) {
        String g = c.meta.get("goal_amount");
        if (g == null) return;
        long goal = Long.parseLong(g);
        if (c.balance < goal) return;
        String name = c.meta.getOrDefault("goal_name", "Цель казны");
        clearGoal(c); // сначала снять цель — защита от повторной награды
        long cdMs = plugin.getConfig().getLong("bank.goal-reward-cooldown-hours", 24) * 3_600_000L;
        long last = Long.parseLong(c.meta.getOrDefault("goal_last", "0"));
        long now = System.currentTimeMillis();
        long exp = 0;
        if (now - last >= cdMs) {
            exp = Math.min(plugin.getConfig().getLong("bank.goal-reward-max-exp", 500), goal / 200);
            meta(c, "goal_last", String.valueOf(now));
        }
        plugin.clans().repo().addHistory(c.id, "BANK", "Достигнута финансовая цель: " + name);
        for (ClanMember m : plugin.clans().membersOf(c)) {
            Player pl = Bukkit.getPlayer(m.uuid);
            if (pl != null) plugin.messages().send(pl, "goal-reached", "name", name, "exp", String.valueOf(exp));
        }
        if (exp > 0) plugin.levels().addExp(c, exp, "GOAL");
    }
}
