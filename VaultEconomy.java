package ru.diamondsmp.clans.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Необязательная интеграция с Vault через рефлексию (без compile-зависимости).
 * Провайдер ищется лениво: экономический плагин может включиться позже нашего.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class VaultEconomy implements Economy {
    private final Logger log;
    private Object provider;
    private Method getBalance, withdraw, deposit, success;
    private boolean warned;

    public VaultEconomy(Logger log) { this.log = log; }

    private boolean resolve() {
        if (provider != null) return true;
        try {
            Class cls = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider reg = Bukkit.getServicesManager().getRegistration(cls);
            if (reg == null) {
                if (!warned) { log.warning("Vault: экономический провайдер не найден (нужен плагин экономики, например EssentialsX)."); warned = true; }
                return false;
            }
            Object p = reg.getProvider();
            getBalance = cls.getMethod("getBalance", OfflinePlayer.class);
            withdraw = cls.getMethod("withdrawPlayer", OfflinePlayer.class, double.class);
            deposit = cls.getMethod("depositPlayer", OfflinePlayer.class, double.class);
            success = withdraw.getReturnType().getMethod("transactionSuccess");
            provider = p;
            log.info("Vault: подключён экономический провайдер " + p.getClass().getSimpleName());
            return true;
        } catch (Throwable t) {
            if (!warned) { log.warning("Vault недоступен: " + t); warned = true; }
            return false;
        }
    }

    @Override
    public synchronized long balance(UUID u) {
        if (!resolve()) return 0;
        try {
            return (long) Math.floor((double) getBalance.invoke(provider, Bukkit.getOfflinePlayer(u)));
        } catch (Throwable t) {
            return 0;
        }
    }

    @Override
    public synchronized boolean withdraw(UUID u, long amount) {
        if (amount < 0 || !resolve()) return false;
        try {
            if (balance(u) < amount) return false;
            Object resp = withdraw.invoke(provider, Bukkit.getOfflinePlayer(u), (double) amount);
            return (boolean) success.invoke(resp);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public synchronized boolean deposit(UUID u, long amount) {
        if (amount < 0 || !resolve()) return false;
        try {
            Object resp = deposit.invoke(provider, Bukkit.getOfflinePlayer(u), (double) amount);
            return (boolean) success.invoke(resp);
        } catch (Throwable t) {
            return false;
        }
    }
}
