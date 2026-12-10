package ru.diamondsmp.clans.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Данные клана (DTO). Изменяется только из главного потока. */
public final class Clan {
    public final int id;
    public volatile String name;
    public volatile String tag;
    public volatile String color;
    public volatile UUID leader;
    public volatile int level = 1;
    public volatile long exp;
    public volatile long totalExp;
    public volatile int points;
    public volatile long balance;
    public final long createdAt;
    public volatile int wins;
    public volatile int losses;
    public volatile int kills;
    public volatile int warPoints;
    public volatile String description = "";
    /** Уровни купленных улучшений: id -> уровень. */
    public final Map<String, Integer> upgrades = new ConcurrentHashMap<>();
    /** Счётчики статистики (достижения, задания). */
    public final Map<String, Long> stats = new ConcurrentHashMap<>();
    /** Строковые данные: титулы, эмблема и т.д. */
    public final Map<String, String> meta = new ConcurrentHashMap<>();
    /** Полученные достижения: id -> время. */
    public final Map<String, Long> achievements = new ConcurrentHashMap<>();
    public final List<QuestInstance> quests = new CopyOnWriteArrayList<>();
    /** Предприятия: id -> уровень, и время следующей выплаты. */
    public final Map<String, Integer> enterprises = new ConcurrentHashMap<>();
    public final Map<String, Long> enterpriseNext = new ConcurrentHashMap<>();

    public Clan(int id, String name, String tag, String color, UUID leader, long createdAt) {
        this.id = id;
        this.name = name;
        this.tag = tag;
        this.color = color;
        this.leader = leader;
        this.createdAt = createdAt;
    }
}
