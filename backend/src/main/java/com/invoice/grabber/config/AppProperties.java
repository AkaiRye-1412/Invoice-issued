package com.invoice.grabber.config;

import java.nio.file.Path;
import java.nio.file.Paths;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 运行期基础配置。
 *
 * <p>令牌与基础目录都由 Electron 启动后端时注入（环境变量），
 * 不落盘、不写日志（04 §2.5 三条约束）。
 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** 启动令牌；Electron 每次启动随机生成，开发期用 application.yml 的固定值。 */
    private String token = "";

    /** 基础目录：data/ 与 logs/ 都挂在它下面。开发期为项目根，生产期为安装目录。 */
    private String baseDir = ".";

    public Path baseDir() {
        return Paths.get(baseDir).toAbsolutePath().normalize();
    }

    public Path dataDir() {
        return baseDir().resolve("data");
    }

    public Path logsDir() {
        return baseDir().resolve("logs");
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getBaseDir() {
        return baseDir;
    }

    public void setBaseDir(String baseDir) {
        this.baseDir = baseDir;
    }
}
