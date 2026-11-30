package com.invoice.grabber.infra.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * SQLite 库文件的启动自检、损坏隔离与每日备份（03 §6.1 / DB-35 / RK7）。
 *
 * <p>三条硬约束：绝不静默重建覆盖、损坏库改名保留、备份只留一份。
 */
public final class DatabaseFiles {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private DatabaseFiles() {
    }

    /**
     * 确保 data 目录存在、库文件可用，返回库文件绝对路径。
     *
     * @throws IllegalStateException 库损坏且已隔离（本次启动必须终止，不继续建库）
     */
    public static Path prepare(Path dataDir) throws IOException {
        Files.createDirectories(dataDir);
        Path db = dataDir.resolve("app.db");

        if (Files.exists(db)) {
            if (!integrityOk(db)) {
                isolateCorrupt(db);
                throw new IllegalStateException(
                        "数据库文件已损坏，原库已保留为 " + db.getFileName() + ".corrupt-<时间戳>，"
                                + "本次启动终止；请人工检查或改用 app.db.bak 恢复后再启动。");
            }
            backupDaily(db);
        }
        return db;
    }

    private static boolean integrityOk(Path db) {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            return rs.next() && "ok".equalsIgnoreCase(rs.getString(1));
        } catch (SQLException e) {
            return false;
        }
    }

    private static void isolateCorrupt(Path db) throws IOException {
        String suffix = ".corrupt-" + LocalDateTime.now().format(TS);
        moveIfExists(db, db.resolveSibling(db.getFileName() + suffix));
        moveIfExists(db.resolveSibling(db.getFileName() + "-wal"),
                db.resolveSibling(db.getFileName() + suffix + "-wal"));
        moveIfExists(db.resolveSibling(db.getFileName() + "-shm"),
                db.resolveSibling(db.getFileName() + suffix + "-shm"));
    }

    private static void moveIfExists(Path from, Path to) throws IOException {
        if (Files.exists(from)) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 每日首启备份一份 app.db.bak；先 checkpoint，避免 WAL 中的内容没进主库文件。 */
    private static void backupDaily(Path db) throws IOException {
        Path bak = db.resolveSibling("app.db.bak");
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        if (Files.exists(bak)) {
            LocalDate bakDate = LocalDate.ofInstant(Files.getLastModifiedTime(bak).toInstant(),
                    ZoneId.systemDefault());
            if (today.equals(bakDate)) {
                return;
            }
        }
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException ignored) {
            // 备份是尽力而为，失败不阻塞启动
        }
        Files.copy(db, bak, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }
}
