package com.invoice.grabber;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import com.invoice.grabber.config.AppProperties;

/**
 * 发票 PDF 抓取工具后端入口。
 *
 * <p>运行形态：由 Electron 主进程以 {@code java -jar} 拉起，仅监听 127.0.0.1，
 * 除健康检查外所有接口要求 {@code X-App-Token}（架构 2.2、Q2）。
 */
@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class InvoiceGrabberApplication {

    public static void main(String[] args) {
        SpringApplication.run(InvoiceGrabberApplication.class, args);
    }
}
