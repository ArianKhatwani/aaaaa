package ru.diamondsmp.clans.db;

import ru.diamondsmp.clans.model.QuestInstance;
import ru.diamondsmp.clans.model.War;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Хранилище расширенных данных: статистика, достижения, задания, дипломатия, территории, войны. */
public final class ExtraRepository {
    public record RelRow(int a, int b, String type, long since) {}
    public record TerrRow(String id, int clanId, long since) {}
    public record OfferRow(int id, int clanId, String seller, String sellerName, String item, long price, long createdAt) {}
    public record MarketTx(String buyer, String seller, String item, long price, long ts) {}
    public record RoleRow(String roleId, int clanId, String name, String symbol, String color, int priority, String perms) {}
    public record RolePermRow(int clanId, String roleId, String perms) {}
    public record SupporterRow(int warId, int clanId, int sideId) {}
    public record EnterpriseRow(int clanId, String entId, int level, long nextPayout) {}
    public record OrderRow(int id, int clanId, String material, int remaining, long unit, String createdBy, long createdAt) {}
    public record NyStruct(int id, int clanId, String type, String world, double x, double y, double z, double yaw) {}
    public record NyPlayer(String uuid, String effect, long lastGift) {}
    public record TokenLogRow(String name, long ts, String source) {}
    public record HistoryRow(String type, String text, long ts) {}
    public record Extra(Map<Integer, Map<String, Long>> stats, Map<Integer, Map<String, String>> meta,
                        Map<Integer, Map<String, Long>> achievements, List<QuestInstance> quests,
                        List<RelRow> relations, List<TerrRow> territories, List<War> activeWars, int maxQuestId, int maxWarId) {}

    private final Database db;

    public ExtraRepository(Database db) { this.db = db; }

    private static War war(ResultSet r) throws Exception {
        return new War(r.getInt("id"), r.getInt("clan_a"), r.getInt("clan_b"), r.getString("name_a"), r.getString("name_b"),
                r.getString("format"), r.getString("state"), r.getString("territory"), r.getLong("prep_end"),
                r.getLong("end_ts"), r.getInt("score_a"), r.getInt("score_b"), r.getInt("winner"), r.getLong("created_at"));
    }

    public Extra loadAll() throws Exception {
        return db.query(c -> {
            Map<Integer, Map<String, Long>> stats = new HashMap<>();
            Map<Integer, Map<String, String>> meta = new HashMap<>();
            Map<Integer, Map<String, Long>> ach = new HashMap<>();
            List<QuestInstance> quests = new ArrayList<>();
            List<RelRow> rels = new ArrayList<>();
            List<TerrRow> terrs = new ArrayList<>();
            List<War> wars = new ArrayList<>();
            int maxQ = 0, maxW = 0;
            try (Statement st = c.createStatement()) {
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_stats")) {
                    while (r.next()) stats.computeIfAbsent(r.getInt("clan_id"), k -> new HashMap<>()).put(r.getString("k"), r.getLong("v"));
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_meta")) {
                    while (r.next()) meta.computeIfAbsent(r.getInt("clan_id"), k -> new HashMap<>()).put(r.getString("k"), r.getString("v"));
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_achievements")) {
                    while (r.next()) ach.computeIfAbsent(r.getInt("clan_id"), k -> new HashMap<>()).put(r.getString("ach_id"), r.getLong("ts"));
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_quests")) {
                    while (r.next()) {
                        quests.add(new QuestInstance(r.getInt("id"), r.getInt("clan_id"), r.getString("period"), r.getString("template"),
                                r.getLong("progress"), r.getLong("target"), r.getLong("expires_at"), r.getInt("completed") == 1, r.getString("data")));
                        maxQ = Math.max(maxQ, r.getInt("id"));
                    }
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM clan_relations")) {
                    while (r.next()) rels.add(new RelRow(r.getInt("a"), r.getInt("b"), r.getString("type"), r.getLong("since")));
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM territories")) {
                    while (r.next()) terrs.add(new TerrRow(r.getString("id"), r.getInt("clan_id"), r.getLong("since")));
                }
                try (ResultSet r = st.executeQuery("SELECT MAX(id) FROM wars")) {
                    if (r.next()) maxW = r.getInt(1);
                }
                try (ResultSet r = st.executeQuery("SELECT * FROM wars WHERE state != 'ENDED'")) {
                    while (r.next()) wars.add(war(r));
                }
            }
            return new Extra(stats, meta, ach, quests, rels, terrs, wars, maxQ, maxW);
        });
    }

    private void exec(String sql, Object... args) {
        final Object[] a = args.clone();
        db.async(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < a.length; i++) ps.setObject(i + 1, a[i]);
                ps.executeUpdate();
            }
        });
    }

    public void saveStat(int clanId, String k, long v) { exec("INSERT OR REPLACE INTO clan_stats(clan_id,k,v) VALUES(?,?,?)", clanId, k, v); }
    public void saveMeta(int clanId, String k, String v) { exec("INSERT OR REPLACE INTO clan_meta(clan_id,k,v) VALUES(?,?,?)", clanId, k, v); }
    public void deleteMeta(int clanId, String k) { exec("DELETE FROM clan_meta WHERE clan_id=? AND k=?", clanId, k); }
    public void saveAchievement(int clanId, String id, long ts) { exec("INSERT OR REPLACE INTO clan_achievements(clan_id,ach_id,ts) VALUES(?,?,?)", clanId, id, ts); }

    public void saveQuest(QuestInstance q) {
        exec("INSERT OR REPLACE INTO clan_quests(id,clan_id,period,template,progress,target,expires_at,completed,data) VALUES(?,?,?,?,?,?,?,?,?)",
                q.id, q.clanId, q.period, q.template, q.progress, q.target, q.expiresAt, q.completed ? 1 : 0, q.data);
    }
    public void deleteQuest(int id) { exec("DELETE FROM clan_quests WHERE id=?", id); }

    public void saveRelation(int a, int b, String type, long since) { exec("INSERT OR REPLACE INTO clan_relations(a,b,type,since) VALUES(?,?,?,?)", a, b, type, since); }
    public void deleteRelation(int a, int b) { exec("DELETE FROM clan_relations WHERE a=? AND b=?", a, b); }

    public void saveTerritory(String id, int clanId, long since) { exec("INSERT OR REPLACE INTO territories(id,clan_id,since) VALUES(?,?,?)", id, clanId, since); }
    public void deleteTerritory(String id) { exec("DELETE FROM territories WHERE id=?", id); }

    public void saveWar(War w) {
        exec("INSERT OR REPLACE INTO wars(id,clan_a,clan_b,name_a,name_b,format,state,territory,prep_end,end_ts,score_a,score_b,winner,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                w.id, w.clanA, w.clanB, w.nameA, w.nameB, w.format, w.state, w.territory, w.prepEnd, w.endTs, w.scoreA, w.scoreB, w.winner, w.createdAt);
    }

    /** Удаляет данные клана (кроме истории войн). */
    public void deleteClanData(int clanId) {
        exec("DELETE FROM clan_stats WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_meta WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_achievements WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_quests WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_relations WHERE a=? OR b=?", clanId, clanId);
        exec("DELETE FROM territories WHERE clan_id=?", clanId);
        exec("DELETE FROM market_history WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_roles WHERE clan_id=?", clanId);
        exec("DELETE FROM market_orders WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_enterprises WHERE clan_id=?", clanId);
        exec("DELETE FROM clan_role_perms WHERE clan_id=?", clanId);
    }

    public void loadHistory(int clanId, int offset, int limit, Consumer<List<HistoryRow>> cb, Executor main) {
        db.queryAsync(conn -> {
            List<HistoryRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT type,text,ts FROM history WHERE clan_id=? ORDER BY id DESC LIMIT ? OFFSET ?")) {
                ps.setInt(1, clanId);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(new HistoryRow(r.getString(1), r.getString(2), r.getLong(3)));
                }
            }
            return out;
        }, cb, main);
    }

    public void loadRecentWars(int clanId, int limit, Consumer<List<War>> cb, Executor main) {
        db.queryAsync(conn -> {
            List<War> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM wars WHERE state='ENDED' AND (clan_a=? OR clan_b=?) ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, clanId);
                ps.setInt(2, clanId);
                ps.setInt(3, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(war(r));
                }
            }
            return out;
        }, cb, main);
    }

    /** Время окончания последней войны между кланами (для кулдауна), 0 если не было. */
    public void loadLastWarEnd(int a, int b, Consumer<Long> cb, Executor main) {
        db.queryAsync(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT MAX(end_ts) FROM wars WHERE state='ENDED' AND ((clan_a=? AND clan_b=?) OR (clan_a=? AND clan_b=?))")) {
                ps.setInt(1, a); ps.setInt(2, b); ps.setInt(3, b); ps.setInt(4, a);
                try (ResultSet r = ps.executeQuery()) { return r.next() ? r.getLong(1) : 0L; }
            }
        }, cb, main);
    }

    /** Последнее окончание войны между парой кланов: ключ "min:max". Блокирующий вызов при старте. */
    public Map<String, Long> loadLastWarEnds() throws Exception {
        return db.query(conn -> {
            Map<String, Long> out = new HashMap<>();
            try (Statement st = conn.createStatement();
                 ResultSet r = st.executeQuery("SELECT clan_a,clan_b,MAX(end_ts) FROM wars WHERE state='ENDED' GROUP BY clan_a,clan_b")) {
                while (r.next()) {
                    String k = Math.min(r.getInt(1), r.getInt(2)) + ":" + Math.max(r.getInt(1), r.getInt(2));
                    out.merge(k, r.getLong(3), Math::max);
                }
            }
            return out;
        });
    }

    // ---------- рынок ----------
    public List<OfferRow> loadOffers() throws Exception {
        return db.query(conn -> {
            List<OfferRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM market_offers")) {
                while (r.next()) out.add(new OfferRow(r.getInt("id"), r.getInt("clan_id"), r.getString("seller"), r.getString("seller_name"),
                        r.getString("item"), r.getLong("price"), r.getLong("created_at")));
            }
            return out;
        });
    }

    public void saveOffer(OfferRow o) {
        exec("INSERT OR REPLACE INTO market_offers(id,clan_id,seller,seller_name,item,price,created_at) VALUES(?,?,?,?,?,?,?)",
                o.id(), o.clanId(), o.seller(), o.sellerName(), o.item(), o.price(), o.createdAt());
    }

    public void deleteOffer(int id) { exec("DELETE FROM market_offers WHERE id=?", id); }

    public void addMarketTx(int clanId, String buyer, String seller, String item, long price, long fee) {
        exec("INSERT INTO market_history(clan_id,buyer,seller,item,price,fee,ts) VALUES(?,?,?,?,?,?,?)",
                clanId, buyer, seller, item, price, fee, System.currentTimeMillis());
    }

    public void loadMarketHistory(int clanId, int limit, Consumer<List<MarketTx>> cb, Executor main) {
        db.queryAsync(conn -> {
            List<MarketTx> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT buyer,seller,item,price,ts FROM market_history WHERE clan_id=? ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, clanId);
                ps.setInt(2, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(new MarketTx(r.getString(1), r.getString(2), r.getString(3), r.getLong(4), r.getLong(5)));
                }
            }
            return out;
        }, cb, main);
    }

    // ---------- роли ----------
    public List<RoleRow> loadCustomRoles() throws Exception {
        return db.query(conn -> {
            List<RoleRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM clan_roles")) {
                while (r.next()) out.add(new RoleRow(r.getString("role_id"), r.getInt("clan_id"), r.getString("name"), r.getString("symbol"),
                        r.getString("color"), r.getInt("priority"), r.getString("perms")));
            }
            return out;
        });
    }

    public List<RolePermRow> loadRolePerms() throws Exception {
        return db.query(conn -> {
            List<RolePermRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM clan_role_perms")) {
                while (r.next()) out.add(new RolePermRow(r.getInt("clan_id"), r.getString("role_id"), r.getString("perms")));
            }
            return out;
        });
    }

    public void saveCustomRole(RoleRow r) {
        exec("INSERT OR REPLACE INTO clan_roles(role_id,clan_id,name,symbol,color,priority,perms) VALUES(?,?,?,?,?,?,?)",
                r.roleId(), r.clanId(), r.name(), r.symbol(), r.color(), r.priority(), r.perms());
    }
    public void deleteCustomRole(String roleId) { exec("DELETE FROM clan_roles WHERE role_id=?", roleId); exec("DELETE FROM clan_role_perms WHERE role_id=?", roleId); }
    public void saveRolePerms(int clanId, String roleId, String perms) { exec("INSERT OR REPLACE INTO clan_role_perms(clan_id,role_id,perms) VALUES(?,?,?)", clanId, roleId, perms); }

    // ---------- союзники в войнах ----------
    public List<SupporterRow> loadSupporters() throws Exception {
        return db.query(conn -> {
            List<SupporterRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM war_supporters")) {
                while (r.next()) out.add(new SupporterRow(r.getInt("war_id"), r.getInt("clan_id"), r.getInt("side_id")));
            }
            return out;
        });
    }
    public void saveSupporter(int warId, int clanId, int sideId) { exec("INSERT OR REPLACE INTO war_supporters(war_id,clan_id,side_id) VALUES(?,?,?)", warId, clanId, sideId); }
    public void deleteSupporter(int warId, int clanId) { exec("DELETE FROM war_supporters WHERE war_id=? AND clan_id=?", warId, clanId); }
    public void deleteSupporters(int warId) { exec("DELETE FROM war_supporters WHERE war_id=?", warId); }

    // ---------- предприятия ----------
    public List<EnterpriseRow> loadEnterprises() throws Exception {
        return db.query(conn -> {
            List<EnterpriseRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM clan_enterprises")) {
                while (r.next()) out.add(new EnterpriseRow(r.getInt("clan_id"), r.getString("ent_id"), r.getInt("level"), r.getLong("next_payout")));
            }
            return out;
        });
    }
    public void saveEnterprise(int clanId, String entId, int level, long nextPayout) {
        exec("INSERT OR REPLACE INTO clan_enterprises(clan_id,ent_id,level,next_payout) VALUES(?,?,?,?)", clanId, entId, level, nextPayout);
    }

    // ---------- заказы казны ----------
    public List<OrderRow> loadOrders() throws Exception {
        return db.query(conn -> {
            List<OrderRow> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM market_orders")) {
                while (r.next()) out.add(new OrderRow(r.getInt("id"), r.getInt("clan_id"), r.getString("material"), r.getInt("remaining"),
                        r.getLong("unit_price"), r.getString("created_by"), r.getLong("created_at")));
            }
            return out;
        });
    }
    public void saveOrder(OrderRow o) {
        exec("INSERT OR REPLACE INTO market_orders(id,clan_id,material,remaining,unit_price,created_by,created_at) VALUES(?,?,?,?,?,?,?)",
                o.id(), o.clanId(), o.material(), o.remaining(), o.unit(), o.createdBy(), o.createdAt());
    }
    public void deleteOrder(int id) { exec("DELETE FROM market_orders WHERE id=?", id); }

    // ---------- новогодняя косметика ----------
    public List<NyStruct> loadNyStructures() throws Exception {
        return db.query(conn -> {
            List<NyStruct> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM ny_structures")) {
                while (r.next()) out.add(new NyStruct(r.getInt("id"), r.getInt("clan_id"), r.getString("type"), r.getString("world"),
                        r.getDouble("x"), r.getDouble("y"), r.getDouble("z"), r.getDouble("yaw")));
            }
            return out;
        });
    }
    public List<NyPlayer> loadNyPlayers() throws Exception {
        return db.query(conn -> {
            List<NyPlayer> out = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM ny_players")) {
                while (r.next()) out.add(new NyPlayer(r.getString("uuid"), r.getString("effect"), r.getLong("last_gift")));
            }
            return out;
        });
    }
    public void saveNyStructure(NyStruct s) {
        exec("INSERT OR REPLACE INTO ny_structures(id,clan_id,type,world,x,y,z,yaw) VALUES(?,?,?,?,?,?,?,?)",
                s.id(), s.clanId(), s.type(), s.world(), s.x(), s.y(), s.z(), s.yaw());
    }
    public void deleteNyStructure(int id) { exec("DELETE FROM ny_structures WHERE id=?", id); }
    public void deleteNyStructuresOfClan(int clanId) { exec("DELETE FROM ny_structures WHERE clan_id=?", clanId); }
    public void saveNyPlayer(String uuid, String effect, long lastGift) {
        exec("INSERT OR REPLACE INTO ny_players(uuid,effect,last_gift) VALUES(?,?,?)", uuid, effect, lastGift);
    }

    // ---------- шляпы, адвент, токены ----------
    public Map<String, Set<String>> loadHats() throws Exception {
        return db.query(conn -> {
            Map<String, Set<String>> out = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM player_hats")) {
                while (r.next()) out.computeIfAbsent(r.getString("uuid"), k -> new HashSet<>()).add(r.getString("hat_id"));
            }
            return out;
        });
    }
    public Map<String, String> loadEquipped() throws Exception {
        return db.query(conn -> {
            Map<String, String> out = new HashMap<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT * FROM hat_equipped")) {
                while (r.next()) out.put(r.getString("uuid"), r.getString("hat_id"));
            }
            return out;
        });
    }
    public void saveHat(String uuid, String hat) { exec("INSERT OR IGNORE INTO player_hats(uuid,hat_id) VALUES(?,?)", uuid, hat); }
    public void deleteHat(String uuid, String hat) { exec("DELETE FROM player_hats WHERE uuid=? AND hat_id=?", uuid, hat); }
    public void saveEquipped(String uuid, String hat) { exec("INSERT OR REPLACE INTO hat_equipped(uuid,hat_id) VALUES(?,?)", uuid, hat); }
    public void deleteEquipped(String uuid) { exec("DELETE FROM hat_equipped WHERE uuid=?", uuid); }

    /** Ключ: uuid:год:день. */
    public Set<String> loadAdventClaims() throws Exception {
        return db.query(conn -> {
            Set<String> out = new HashSet<>();
            try (Statement st = conn.createStatement(); ResultSet r = st.executeQuery("SELECT uuid,year,day FROM advent_claims")) {
                while (r.next()) out.add(r.getString(1) + ":" + r.getInt(2) + ":" + r.getInt(3));
            }
            return out;
        });
    }
    public void saveAdventClaim(String uuid, int year, int day) {
        exec("INSERT OR IGNORE INTO advent_claims(uuid,year,day,ts) VALUES(?,?,?,?)", uuid, year, day, System.currentTimeMillis());
    }

    public void addTokenLog(String uuid, String name, String source) {
        exec("INSERT INTO token_log(uuid,name,ts,source) VALUES(?,?,?,?)", uuid, name, System.currentTimeMillis(), source);
    }
    public void loadTokenLog(int limit, Consumer<List<TokenLogRow>> cb, Executor main) {
        db.queryAsync(conn -> {
            List<TokenLogRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT name,ts,source FROM token_log ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, limit);
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) out.add(new TokenLogRow(r.getString(1), r.getLong(2), r.getString(3)));
                }
            }
            return out;
        }, cb, main);
    }
}
