package com.interview.auth.support;

import com.interview.auth.config.RegistrationCodeProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 仅信任配置中的代理，防止任意 X-Forwarded-For 绕过来源限流。 */
@Component
@RequiredArgsConstructor
public class RegistrationRequestSource {
    private final RegistrationCodeProperties properties;

    public String currentIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return "internal";
        var request = attributes.getRequest();
        String remote = request.getRemoteAddr();
        if (!literal(remote)) return "unknown";
        if (!trusted(remote)) return remote;
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.length() > 1024) return remote;
        // 从最靠近服务器的一跳向外查找，只跨越可信代理，不采用客户端任意指定的第一项。
        String current = remote;
        String[] hops = forwarded.split(",", -1);
        for (int index = hops.length - 1; index >= 0 && trusted(current); index--) {
            String next = hops[index].trim();
            if (!literal(next)) return remote;
            current = next;
        }
        return current;
    }

    private boolean trusted(String ip) {
        return properties.getTrustedProxies().stream().anyMatch(cidr -> new IpAddressMatcher(cidr).matches(ip));
    }

    private boolean literal(String ip) {
        return ip != null && ip.matches("[0-9a-fA-F:.]+") && (ip.contains(".") || ip.contains(":"));
    }
}
