package ru.diamondsmp.clans.db;

import ru.diamondsmp.clans.model.Clan;
import ru.diamondsmp.clans.model.ClanMember;
import ru.diamondsmp.clans.model.Tx;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Хранилище. Параметры снимаются в вызывающем потоке, запись идёт асинхронно. */
public final class ClanRepository {
    public record Snapshot(List<Clan> clans, List<ClanMember> members, Map<UUID, Long> balances,
                           Map<Integer, Map<String, Integer>> upgrades) {}
    public record Withdrawal(UUID uuid, long ts, long amount) {}

    private final Database db;

    public ClanRepository(Database db) { this.db = db; }

    public Snapshot loadAll() throws Exception {
        return db.query(c -> {
            List<Clan> clans = new ArrayList<>();
            List<ClanMember> members = new ArrayList<>();
            Map<UUID, Long> balances = new HashMap<>();
            Map<Integer, Map<String, Integer>> upgrades = new HashMap<>();
            try (Statement st = c.createStatement()) {
                try (ResultSet r = st.executeQuery("SELECT * FROM clans")) {
                    while (r.next()) {
                        Clan cl = new Clan(r.getInt("id"), r.getString("name"), r.getString("tag"),
                                r.getString("color"), UUID.fromString(r.getString("leader")), r.getLong("created_at"));
                        cl.level = r.getInt("level");
                        cl.exp = r.getLong("exp");
                        cl.totalExp = r.getLong("total_exp");
                        cl.points = r.getInt("points");
                        cl.balance = r.getLong("balance");
                        cl.wins = r.getInt("wins");
                        cl.losses = r.getInt("losses");
                        cl.kills = r.getInt("kills");
                        cl.warPoints = r.getInt("war_points");
                        cl.description = r.getString("description");
                        clans.add(cl);
                    }
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM members")) {
                    while (r.next()) {
                        members.add(new ClanMember(UUID.fromString(r.getString("uuid")), r.getString("name"),
                                r.getInt("clan_id"), r.getString("role"), r.getLong("joined_at")));
                    }
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM balances")) {
                    while (r.next()) balances.put(UUID.fromString(r.getString("uuid")), r.getLong("balance"));
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_upgrades")) {
                    while (r.next()) upgrades.computeIfAbsent(r.getInt("clan_id"), k -> new HashMap<>())
                            .put(r.getString("upgrade_id"), r.getInt("level"));
                }
            }
            return new Snapshot(clans, members, balances, upgrades);
        });
    }

    public void saveClan(Clan c) {
        final Object[] a = {c.id, c.name, c.tag, c.color, c.leader.toString(), c.level, c.exp, c.totalExp, c.points,
                c.balance, c.createdAt, c.wins, c.losses, c.kills, c.warPoints, c.description};
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO clans(id,name,tag,color,leader,level,exp,total_exp,points,balance,created_at,wins,losses,kills,war_points,description) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET "
                            + "name=excluded.name,tag=excluded.tag,color=excluded.color,leader=excluded.leader,level=excluded.level,"
                            + "exp=excluded.exp,total_exp=excluded.total_exp,points=excluded.points,balance=excluded.balance,"
                            + "wins=excluded.wins,losses=excluded.losses,kills=excluded.kills,war_points=excluded.war_points,"
                            + "description=excluded.description")) {
                for (int i = 0; i < a.length; i++) ps.setObject(i + 1, a[i]);
                ps.executeUpdate();
            }
        });
    }

    public void deleteClan(int clanId) {
        db.async(conn -> {
            for (String sql : new String[]{"DELETE FROM members WHERE clan_id=?", "DELETE FROM history WHERE clan_id=?", "DELETE FROM clan_upgrades WHERE clan_id=?", "DELETE FROM transactions WHERE clan_id=?", "DELETE FROM clans WHERE id=?"}) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, clanId);
                    ps.executeUpdate();
                }
            }
        });
    }

    public void saveMember(ClanMember m) {
        final Object[] a = {m.uuid.toString(), m.name, m.clanId, m.roleId, m.joinedAt};
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO members(uuid,name,clan_id,role,joined_at) VALUES(?,?,?,?,?)")) {
                for (int i = 0; i < a.length; i++) ps.setObject(i + 1, a[i]);
                ps.executeUpdate();
            }
        });
    }

    public void deleteMember(UUID uuid) {
        final String u = uuid.toString();
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM members WHERE uuid=?")) {
                ps.setString(1, u);
                ps.executeUpdate();
            }
        });
    }

    public void addHistory(int clanId, String type, String text) {
        final long ts = System.currentTimeMillis();
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO history(clan_id,type,text,ts) VALUES(?,?,?,?)")) {
                ps.setInt(1, clanId);
                ps.setString(2, type);
                ps.setString(3, text);
                ps.setLong(4, ts);
                ps.executeUpdate();
            }
        });
    }

    public void saveBalance(UUID uuid, long balance) {
        final String u = uuid.toString();
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO balances(uuid,balance) VALUES(?,?)")) {
                ps.setString(1, u);
                ps.setLong(2, balance);
                ps.executeUpdate();
            }
        });
    }

    // ---------- улучшения ----------
    public void saveUpgrade(int clanId, String upgradeId, int level) {
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO clan_upgrades(clan_id,upgrade_id,level) VALUES(?,?,?)")) {
                ps.setInt(1, clanId);
                ps.setString(2, upgradeId);
                ps.setInt(3, level);
                ps.executeUpdate();
            }
        });
    }

    // ---------- транзакции казны ----------
    public void addTransaction(int clanId, UUID uuid, String name, String type, long amount, long balanceAfter) {
        final long ts = System.currentTimeMillis();
        final String u = uuid.toString();
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO transactions(clan_id,uuid,name,type,amount,balance_after,ts) VALUES(?,?,?,?,?,?,?)")) {
                ps.setInt(1, clanId);
                ps.setString(2, u);
                ps.setString(3, name);
                ps.setString(4, type);
                ps.setLong(5, amount);
                ps.setLong(6, balanceAfter);
                ps.setLong(7, ts);
                ps.executeUpdate();
            }
        });
    }

    public void loadTransactions(int clanId, int limit, java.util.function.Consumer<List<Tx>> callback, java.util.concurrent.Executor main) {
        db.queryAsync(conn -> {
            List<Tx> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT name,type,amount,balance_after,ts FROM transactions WHERE clan_id=? ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, clanId);
                ps.setInt(2, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(new Tx(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5)));
                }
            }
            return out;
        }, callback, main);
    }

    /** Снятия за период (восстановление суточных лимитов после рестарта). Блокирующий вызов при старте. */
    public List<Withdrawal> loadWithdrawalsSince(long since) throws Exception {
        return db.query(conn -> {
            List<Withdrawal> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT uuid,ts,amount FROM transactions WHERE type='WITHDRAW' AND ts>=?")) {
                ps.setLong(1, since);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(new Withdrawal(UUID.fromString(r.getString(1)), r.getLong(2), r.getLong(3)));
                }
            }
            return out;
        });
    }
}
