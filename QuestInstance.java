package ru.diamondsmp.clans.model;

public final class QuestInstance {
    public final int id;
    public final int clanId;
    public final String period;
    public final String template;
    public volatile long progress;
    public final long target;
    public final long expiresAt;
    public volatile boolean completed;
    public volatile String data;

    public QuestInstance(int id, int clanId, String period, String template, long progress, long target,
                         long expiresAt, boolean completed, String data) {
        this.id = id;
        this.clanId = clanId;
        this.period = period;
        this.template = template;
        this.progress = progress;
        this.target = target;
        this.expiresAt = expiresAt;
        this.completed = completed;
        this.data = data == null ? "" : data;
    }
}
