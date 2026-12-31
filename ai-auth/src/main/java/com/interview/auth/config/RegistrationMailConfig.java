package com.interview.auth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.StringUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** 生产环境专用邮件装配，不允许配置缺失时回退为控制台发送。 */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
public class RegistrationMailConfig {
    @Bean("registrationMailSender")
    public JavaMailSender registrationMailSender(RegistrationMailProperties config) {
        // 1. 在创建客户端之前校验必填项，错误信息只列配置名称，不拼接配置值。
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(config.getHost())) missing.add("MAIL_HOST");
        if (!StringUtils.hasText(config.getUsername())) missing.add("MAIL_USERNAME");
        if (!StringUtils.hasText(config.getPassword())) missing.add("MAIL_PASSWORD");
        if (!StringUtils.hasText(config.getFrom())) missing.add("MAIL_FROM");
        if (!missing.isEmpty()) throw new IllegalStateException("生产邮件配置缺失: " + String.join(", ", missing));
        if (config.getPort() < 1 || config.getPort() > 65535 || config.getConnectionTimeoutMs() < 1
                || config.getReadTimeoutMs() < 1 || config.getWriteTimeoutMs() < 1
                || config.isSsl() == config.isStarttls()) {
            throw new IllegalStateException("邮件端口、超时必须有效，MAIL_SSL 与 MAIL_STARTTLS 必须且只能启用一个");
        }
        if (!config.getUsername().equalsIgnoreCase(config.getFrom())
                || config.getFrom().contains("\r") || config.getFrom().contains("\n")
                || config.getFromName() == null || config.getFromName().contains("\r") || config.getFromName().contains("\n")) {
            throw new IllegalStateException("MAIL_FROM 必须与 MAIL_USERNAME 一致，发件信息不能包含换行");
        }
        try {
            var address = new jakarta.mail.internet.InternetAddress(config.getFrom(), true);
            address.validate();
            if (!config.getFrom().contains("@") || !config.getFrom().equals(address.getAddress())) throw new IllegalArgumentException();
        } catch (Exception e) {
            throw new IllegalStateException("MAIL_FROM 必须为合法邮箱地址");
        }
        // 2. 加密连接保留证书及主机名校验，并为所有阻塞操作设置有限超时。
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(config.getHost()); sender.setPort(config.getPort());
        sender.setUsername(config.getUsername()); sender.setPassword(config.getPassword());
        sender.setDefaultEncoding("UTF-8");
        Properties properties = sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.ssl.enable", String.valueOf(config.isSsl()));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.starttls.enable", String.valueOf(config.isStarttls()));
        properties.setProperty("mail.smtp.starttls.required", String.valueOf(config.isStarttls()));
        properties.setProperty("mail.smtp.connectiontimeout", String.valueOf(config.getConnectionTimeoutMs()));
        properties.setProperty("mail.smtp.timeout", String.valueOf(config.getReadTimeoutMs()));
        properties.setProperty("mail.smtp.writetimeout", String.valueOf(config.getWriteTimeoutMs()));
        properties.setProperty("mail.debug", "false");
        return sender;
    }
}
