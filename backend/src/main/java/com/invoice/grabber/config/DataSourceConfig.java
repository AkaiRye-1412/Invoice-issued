package com.invoice.grabber.config;

import java.nio.file.Path;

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
            log.info("schema.sql 执行完成（幂等）");
        };
    }
}
