package com.interview.auth.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** SMTP 配置只从环境配置读取，不在日志或管理接口中回显凭据。 */
@Getter
@Setter
@Component
@ConfigurationProperties("registration.mail")
public class RegistrationMailProperties {
    private String host;
    private int port = 465;
    private String username;
    private String password;
    private String from;
    private String fromName = "AI 面试复盘系统";
    private boolean ssl = true;
    private boolean starttls;
    private int connectionTimeoutMs = 5000;
    private int readTimeoutMs = 5000;
    private int writeTimeoutMs = 5000;
}
