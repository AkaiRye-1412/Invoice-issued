package com.invoice.grabber.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.invoice.grabber.infra.mail.JakartaMailConnector;
import com.invoice.grabber.infra.mail.MailConnector;
import com.invoice.grabber.infra.mail.MailEndpoint;

/**
 * 邮件连接装配（M2）。
 *
 * <p>端点固定为 {@link MailEndpoint#QQ}（IC1）：不给界面、不给配置文件留入口。
 * 把 {@link MailEndpoint} 暴露成 bean 只是为了让测试能注入"不可达端点"验证 {@code 3002}。
 */
@Configuration
public class MailConfig {

    @Bean
    public MailEndpoint mailEndpoint() {
        return MailEndpoint.QQ;
    }

    /** destroyMethod 关闭登录线程池。 */
    @Bean(destroyMethod = "close")
    public MailConnector mailConnector(MailEndpoint endpoint) {
        return new JakartaMailConnector(endpoint);
    }
}
