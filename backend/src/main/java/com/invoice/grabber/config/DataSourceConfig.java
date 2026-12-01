package com.invoice.grabber.config;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.invoice.grabber.infra.db.DatabaseFiles;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 数据源装配。
 *
 * <p>顺序很关键：先做库文件自检/隔离/备份，再建连接池，最后执行 {@code schema.sql}（幂等）。
 * 这样"库损坏"能在连接池初始化前就被拦住，不会带着坏库继续跑。
 */
@Configuration
public class DataSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(DataSourceConfig.class);

    @Bean
    public DataSource dataSource(AppProperties props) {
        Path db;
        try {
            db = DatabaseFiles.prepare(props.dataDir());
        } catch (Exception e) {
            throw new IllegalStateException("初始化数据库失败：" + e.getMessage(), e);
        }
        log.info("SQLite 库文件：{}", db);

        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("sqlite-pool");
        cfg.setDriverClassName("org.sqlite.JDBC");
        cfg.setJdbcUrl("jdbc:sqlite:" + db);
        cfg.setMaximumPoolSize(4);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(10_000);
        return new HikariDataSource(cfg);
    }

    /** 启动即建表（schema 幂等，DB-01），不引入 Flyway。 */
    @Bean
    public ApplicationRunner schemaInitializer(DataSource dataSource) {
        return args -> {
            ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                    new ClassPathResource("db/schema.sql"));
            populator.setSqlScriptEncoding("UTF-8");
            populator.setContinueOnError(false);
            populator.execute(dataSource);
            migrateInvoiceNo(dataSource);
            log.info("schema.sql 执行完成（幂等）");
        };
    }

    /**
     * v2 迁移：老库里 {@code grab_record} 没有 {@code invoice_no} 列。
     *
     * <p>{@code CREATE TABLE IF NOT EXISTS} 对已存在的表不会补列，唯一索引也会因缺列而建失败，
     * 所以这里显式检查并 {@code ALTER TABLE ADD COLUMN}。SQLite 的 ADD COLUMN 是幂等安全的
     * 前提是"先判断有没有"，故先读 {@code PRAGMA table_info}。
     */
    private static void migrateInvoiceNo(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement()) {
            boolean hasColumn = false;
            try (ResultSet rs = st.executeQuery("PRAGMA table_info(grab_record)")) {
                while (rs.next()) {
                    if ("invoice_no".equalsIgnoreCase(rs.getString("name"))) {
                        hasColumn = true;
                        break;
                    }
                }
            }
            if (!hasColumn) {
                st.execute("ALTER TABLE grab_record ADD COLUMN invoice_no TEXT");
                log.info("已为 grab_record 增加 invoice_no 列（v2 迁移）");
            }
            st.execute("CREATE INDEX IF NOT EXISTS idx_grab_invoice_no ON grab_record (save_dir, invoice_no)");
        } catch (SQLException e) {
            throw new IllegalStateException("数据库迁移失败（invoice_no）：" + e.getMessage(), e);
        }
    }
}
