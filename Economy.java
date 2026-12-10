package ru.diamondsmp.clans.economy;

import java.util.UUID;

/** Экономика плагина: собственная валюта или Vault. Суммы — целые, отрицательные запрещены. */
public interface Economy {
    long balance(UUID player);

    /** @return true, если списание выполнено. */
    boolean withdraw(UUID player, long amount);

    /** @return true, если зачисление выполнено. */
    boolean deposit(UUID player, long amount);
}
