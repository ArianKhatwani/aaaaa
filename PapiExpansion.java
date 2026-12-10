package ru.diamondsmp.clans.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import ru.diamondsmp.clans.DiamondClans;

/** Необязательная интеграция: %diamondclans_name%, %diamondclans_tag% и т.д. */
public final class PapiExpansion extends PlaceholderExpansion {
    private final DiamondClans plugin;

    public PapiExpansion(DiamondClans plugin) { this.plugin = plugin; }

    @Override public @NotNull String getIdentifier() { return "diamondclans"; }
    @Override public @NotNull String getAuthor() { return "DiamondSMP"; }
    @Override public @NotNull String getVersion() { return plugin.getPluginMeta().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        if (player == null) return "";
        String res = plugin.placeholders().applyForUuid(player.getUniqueId(), "%clan_" + params + "%");
        return res.equals("%clan_" + params + "%") ? null : res;
    }
}
