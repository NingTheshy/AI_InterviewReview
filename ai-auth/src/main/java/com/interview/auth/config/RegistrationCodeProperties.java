package com.interview.auth.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import java.util.List;

/** 注册验证码规则；配置不合法时立即拒绝启动。 */
@Data
@Component
@ConfigurationProperties("registration.code")
public class RegistrationCodeProperties {
    private int ttlSeconds = 300;
    private int cooldownSeconds = 60;
    private int maxErrors = 5;
    private int emailDailyLimit = 10;
    private int ipHourlyLimit = 20;
    private int globalDailyLimit = 200;
    private int sendLeaseSeconds = 30;
    private String keyPrefix = "auth:registration:v1:";
    private List<String> trustedProxies = List.of();

    @PostConstruct
    public void validate() {
        // 空环境变量按未配置处理；代理地址必须在启动时验证，避免运行时绕过来源限额。
        trustedProxies = trustedProxies == null ? List.of() : trustedProxies.stream()
                .filter(value -> value != null && !value.isBlank()).map(String::trim).toList();
        try {
            trustedProxies.forEach(org.springframework.security.web.util.matcher.IpAddressMatcher::new);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("REGISTRATION_TRUSTED_PROXIES 必须是有效 IP 或 CIDR");
        }
        if (ttlSeconds < 1 || cooldownSeconds < 1 || maxErrors < 1 || emailDailyLimit < 1
                || ipHourlyLimit < 1 || globalDailyLimit < 1 || sendLeaseSeconds < 1
                || keyPrefix == null || keyPrefix.isBlank()) {
            throw new IllegalStateException("registration.code 的期限、次数和限额必须为正数，key-prefix不能为空");
        }
    }
}
