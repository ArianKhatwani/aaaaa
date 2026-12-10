package ru.diamondsmp.clans.db;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * SQLite с единственным соединением. Все обращения к соединению идут только
 * через выделенный поток, поэтому главный поток сервера не блокируется
 * (кроме разовой загрузки данных при старте плагина).
 */
public final class Database implements AutoCloseable {
    @FunctionalInterface
    public interface SqlTask { void run(Connection c) throws Exception; }

    @FunctionalInterface
    public interface SqlQuery<T> { T run(Connection c) throws Exception; }

    private final Connection connection;
    private final ExecutorService executor;
    private final Logger log;

    public Database(File file, Logger log) throws Exception {
        this.log = log;
        Class.forName("org.sqlite.JDBC");
        this.connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        this.executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "DiamondClans-DB"));
        query(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA busy_timeout=5000");
                try (InputStream in = Database.class.getResourceAsStream("/schema.sql")) {
                    if (in == null) throw new SQLException("schema.sql не найден в JAR");
                    String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    for (String part : sql.split(";")) {
                        if (!part.isBlank()) st.execute(part.trim());
                    }
                }
            }
            return null;
        });
    }

    /** Асинхронная запись. */
    public void async(SqlTask task) {
        executor.execute(() -> {
            try {
                task.run(connection);
            } catch (Throwable t) {
                log.severe("Ошибка SQL: " + t);
            }
        });
    }

    /** Блокирующий запрос (используется только при старте плагина). */
    public <T> T query(SqlQuery<T> q) throws Exception {
        return executor.submit(() -> q.run(connection)).get();
    }

    /** Асинхронное чтение: результат передаётся в callback через main-executor (главный поток). */
    public <T> void queryAsync(SqlQuery<T> q, java.util.function.Consumer<T> callback, java.util.concurrent.Executor main) {
        executor.execute(() -> {
            try {
                T r = q.run(connection);
                main.execute(() -> callback.accept(r));
            } catch (Throwable t) {
                log.severe("Ошибка SQL: " + t);
            }
        });
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                log.warning("Очередь записи БД не завершилась за 15 секунд.");
            }
            connection.close();
        } catch (Exception e) {
            log.warning("Ошибка закрытия БД: " + e);
        }
    }
}
