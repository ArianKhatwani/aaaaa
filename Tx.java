package ru.diamondsmp.clans.model;

public record Tx(String player, String type, long amount, long balanceAfter, long ts) {}
