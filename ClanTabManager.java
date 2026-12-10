package ru.diamondsmp.clans.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import ru.diamondsmp.clans.DiamondClans;
import ru.diamondsmp.clans.Messages;
import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Role;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Отображение клана в TAB и над головой через команды scoreboard (основной scoreboard).
 * Для каждого игрока своя команда с префиксом "dc"/"dz" — конфликтов между игроками нет;
 * имя команды задаёт порядок сортировки в TAB (по клану, затем по рангу).
 */
public final class ClanTabManager {
    private static final String PLAYER_TOKEN = "%player_name%";
    private final DiamondClans plugin;
    private final Map<UUID, String> teamOf = new HashMap<>();

    public ClanTabManager(DiamondClans plugin) { this.plugin = plugin; }

    private Scoreboard board() { return Bukkit.getScoreboardManager().getMainScoreboard(); }

    public void cleanupLeftovers() {
        Scoreboard sb = board();
        for (Team t : new java.util.ArrayList<>(sb.getTeams())) {
            if (t.getName().startsWith("dc") || t.getName().startsWith("dz")) t.unregister();
        }
        teamOf.clear();
    }

    public void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) apply(p);
    }

    public void refresh(UUID uuid) {
        Player p = Bukkit.getPlayer(uuid);
        if (p != null) apply(p);
    }

    public void apply(Player p) {
        if (!plugin.getConfig().getBoolean("tab.enabled", true)) return;
        ClanMember m = plugin.clans().getMember(p.getUniqueId());
        Clan c = m == null ? null : plugin.clans().getClan(m.clanId);
        String short7 = p.getUniqueId().toString().replace("-", "");
        String teamName;
        String fmt;
        if (c == null || m == null) {
            teamName = "dz" + short7.substring(0, 12);
            fmt = plugin.getConfig().getString("tab.formats.no-clan", PLAYER_TOKEN);
        } else {
            Role role = plugin.roles().get(m.roleId);
            int rank = 9 - Math.min(9, role.priority() / 11);
            teamName = "dc" + String.format("%4s", Integer.toString(c.id, 36)).replace(' ', '0') + rank + short7.substring(0, 7);
            fmt = plugin.getConfig().getString("tab.formats." + m.roleId,
                    plugin.getConfig().getString("tab.formats.default", PLAYER_TOKEN));
            fmt = plugin.placeholders().applyClan(c, m, fmt);
        }
        if (c == null) fmt = plugin.placeholders().applyClan(null, null, fmt);

        int idx = fmt.indexOf(PLAYER_TOKEN);
        String before = idx >= 0 ? fmt.substring(0, idx) : "";
        String after = idx >= 0 ? fmt.substring(idx + PLAYER_TOKEN.length()) : "";

        Scoreboard sb = board();
        String old = teamOf.get(p.getUniqueId());
        if (old != null && !old.equals(teamName)) {
            Team ot = sb.getTeam(old);
            if (ot != null) {
                ot.removeEntry(p.getName());
                if (ot.getEntries().isEmpty()) ot.unregister();
            }
        }
        Team t = sb.getTeam(teamName);
        if (t == null) t = sb.registerNewTeam(teamName);
        boolean overhead = plugin.getConfig().getBoolean("tab.overhead", true);
        t.prefix(overhead ? Messages.color(before) : Component.empty());
        t.suffix(overhead ? Messages.color(after) : Component.empty());
        t.color(NamedTextColor.WHITE);
        if (!t.hasEntry(p.getName())) t.addEntry(p.getName());
        teamOf.put(p.getUniqueId(), teamName);

        p.playerListName(Messages.color(before + p.getName() + after));
    }

    public void remove(Player p) {
        String old = teamOf.remove(p.getUniqueId());
        if (old == null) return;
        Team t = board().getTeam(old);
        if (t != null) {
            t.removeEntry(p.getName());
            if (t.getEntries().isEmpty()) t.unregister();
        }
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.playerListName(null);
        }
        cleanupLeftovers();
    }
}
