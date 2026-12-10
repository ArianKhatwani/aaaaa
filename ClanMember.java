package ru.diamondsmp.clans.model;

import java.util.UUID;

public final class ClanMember {
    public final UUID uuid;
    public volatile String name;
    public final int clanId;
    public volatile String roleId;
    public final long joinedAt;

    public ClanMember(UUID uuid, String name, int clanId, String roleId, long joinedAt) {
        this.uuid = uuid;
        this.name = name;
        this.clanId = clanId;
        this.roleId = roleId;
        this.joinedAt = joinedAt;
    }
}
