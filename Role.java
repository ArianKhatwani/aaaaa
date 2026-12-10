package ru.diamondsmp.clans.model;

import java.util.Set;

public record Role(String id, String name, String symbol, String color, int priority, Set<String> permissions) {
    public boolean has(String permission) {
        return permissions.contains("*") || permissions.contains(permission);
    }
}
