package ru.diamondsmp.clans.economy;

import ru.diamondsmp.clans.db.ClanRepository;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Собственная валюта плагина. Операции атомарны в главном потоке; запись в БД асинхронна. */
public final class InternalEconomy implements Economy {
    private final Map<UUID, Long> balances = new ConcurrentHashMap<>();
    private final ClanRepository repo;
    private volatile long startingBalance;

    public InternalEconomy(ClanRepository repo, Map<UUID, Long> loaded, long startingBalance) {
        this.repo = repo;
        this.balances.putAll(loaded);
        this.startingBalance = startingBalance;
    }

    public void setStartingBalance(long v) { this.startingBalance = Math.max(0, v); }

    @Override
    public synchronized long balance(UUID u) {
        Long b = balances.get(u);
        if (b == null) {
            b = startingBalance;
            balances.put(u, b);
            repo.saveBalance(u, b);
        }
        return b;
    }

    /** @return true, если списание выполнено. Отрицательные суммы запрещены. */
    @Override
    public synchronized boolean withdraw(UUID u, long amount) {
        if (amount < 0) return false;
        long cur = balance(u);
        if (cur < amount) return false;
        long next = cur - amount;
        balances.put(u, next);
        repo.saveBalance(u, next);
        return true;
    }

    @Override
    public synchronized boolean deposit(UUID u, long amount) {
        if (amount < 0) return false;
        try {
            long next = Math.addExact(balance(u), amount);
            balances.put(u, next);
            repo.saveBalance(u, next);
            return true;
        } catch (ArithmeticException e) {
            return false;
        }
    }
}
