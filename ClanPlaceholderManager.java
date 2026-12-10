package ru.diamondsmp.clans.placeholder;

import org.bukkit.entity.Player;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Внутренние плейсхолдеры %clan_*%. */
public final class ClanPlaceholderManager {
    private final DiamondClans plugin;
    private volatile Map<Integer, Integer> rankCache = new HashMap<>();
    private volatile long rankCacheTime;

    public ClanPlaceholderManager(DiamondClans plugin) { this.plugin = plugin; }

    public int rankOf(Clan c) {
        long now = System.currentTimeMillis();
        if (now - rankCacheTime > 10_000) {
            List<Clan> sorted = plugin.clans().allClans().stream()
                    .sorted(Comparator.comparingInt((Clan x) -> -x.level).thenComparingLong(x -> -x.totalExp))
                    .collect(Collectors.toList());
            Map<Integer, Integer> m = new HashMap<>();
            for (int i = 0; i < sorted.size(); i++) m.put(sorted.get(i).id, i + 1);
            rankCache = m;
            rankCacheTime = now;
        }
        return rankCache.getOrDefault(c.id, 0);
    }

    public String apply(Player p, String text) {
        String t = applyForUuid(p.getUniqueId(), text);
        return t.replace("%player_name%", p.getName());
    }

    public String applyForUuid(UUID uuid, String text) {
        Clan c = plugin.clans().getClanOf(uuid);
        ClanMember m = plugin.clans().getMember(uuid);
        return applyClan(c, m, text);
    }

    /** Не трогает %player_name%. */
    public String applyClan(Clan c, ClanMember m, String text) {
        if (c == null) {
            return text.replace("%role_symbol%", "").replace("%role_color%", "").replace("%role_name%", "")
                    .replace("%clan_name%", "").replace("%clan_tag%", "").replace("%clan_color%", "")
                    .replace("%clan_level%", "0").replace("%clan_exp%", "0").replace("%clan_members%", "0")
                    .replace("%clan_leader%", "").replace("%clan_wins%", "0").replace("%clan_losses%", "0")
                    .replace("%clan_balance%", "0").replace("%clan_rank%", "-").replace("%clan_territories%", "0");
        }
        var role = m == null ? null : plugin.roles().get(m.roleId);
        text = text.replace("%role_symbol%", role == null ? "" : role.symbol())
                .replace("%role_color%", role == null ? "" : role.color())
                .replace("%role_name%", role == null ? "" : role.name());
        return text.replace("%clan_name%", c.name)
                .replace("%clan_tag%", c.tag)
                .replace("%clan_color%", c.color)
                .replace("%clan_level%", String.valueOf(c.level))
                .replace("%clan_exp%", String.valueOf(c.exp))
                .replace("%clan_members%", String.valueOf(plugin.clans().membersOf(c).size()))
                .replace("%clan_leader%", plugin.clans().leaderName(c))
                .replace("%clan_wins%", String.valueOf(c.wins))
                .replace("%clan_losses%", String.valueOf(c.losses))
                .replace("%clan_balance%", String.valueOf(c.balance))
                .replace("%clan_rank%", String.valueOf(rankOf(c)))
                .replace("%clan_territories%", String.valueOf(plugin.territories().countOwned(c.id)));
    }
}
