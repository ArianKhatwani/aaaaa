package ru.diamondsmp.clans.model;

import java.util.UUID;

public record Invite(int clanId, UUID inviter, long expiresAt) {}
