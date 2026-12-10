package ru.diamondsmp.clans.model;

import org.bukkit.Location;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class War {
    public final int id;
    public final int clanA;
    public final int clanB;
    public final String nameA;
    public final String nameB;
    public final String format;
    public volatile String state; // PREP, ACTIVE, ENDED
    public final String territory;
    public volatile long prepEnd;
    public volatile long endTs;
    public volatile int scoreA;
    public volatile int scoreB;
    public volatile int winner;
    public final long createdAt;
    public volatile long lastCaptureTick;
    /** Союзники на стороне воюющих кланов: id клана-союзника -> id стороны (clanA/clanB). */
    public final Map<Integer, Integer> supporters = new ConcurrentHashMap<>();
    public volatile Location chestLoc;
    public volatile long nextChestAt;
    public volatile boolean finalAnnounced;
    public final Set<UUID> participantsA = ConcurrentHashMap.newKeySet();
    public final Set<UUID> participantsB = ConcurrentHashMap.newKeySet();

    public War(int id, int clanA, int clanB, String nameA, String nameB, String format, String state,
               String territory, long prepEnd, long endTs, int scoreA, int scoreB, int winner, long createdAt) {
        this.id = id;
        this.clanA = clanA;
        this.clanB = clanB;
        this.nameA = nameA;
        this.nameB = nameB;
        this.format = format;
        this.state = state;
        this.territory = territory == null ? "" : territory;
        this.prepEnd = prepEnd;
        this.endTs = endTs;
        this.scoreA = scoreA;
        this.scoreB = scoreB;
        this.winner = winner;
        this.createdAt = createdAt;
    }

    public boolean involves(int clanId) { return clanA == clanId || clanB == clanId; }
    public int opponent(int clanId) { return clanA == clanId ? clanB : clanA; }
    public int score(int clanId) { return clanA == clanId ? scoreA : scoreB; }
    public void addScore(int clanId, int pts) { if (clanA == clanId) scoreA += pts; else scoreB += pts; }
    /** Сторона клана в войне: сам клан (если участник), его сторона (если союзник) или 0. */
    public int sideOf(int clanId) {
        if (clanId == clanA || clanId == clanB) return clanId;
        return supporters.getOrDefault(clanId, 0);
    }

    public Set<UUID> participants(int clanId) { return clanA == clanId ? participantsA : participantsB; }
}
