package com.interview.auth.support;

import com.interview.auth.config.RegistrationCodeProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RegistrationRequestSourceTest {
    @Test
    void spoofedHeaderIsIgnoredUnlessImmediateProxyIsTrusted() {
        var properties = new RegistrationCodeProperties();
        var source = new RegistrationRequestSource(properties);
        var request = new MockHttpServletRequest(); request.setRemoteAddr("192.0.2.1");
        request.addHeader("X-Forwarded-For", "1.1.1.1, 198.51.100.2");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertEquals("192.0.2.1", source.currentIp());
            properties.setTrustedProxies(List.of("192.0.2.0/24"));
            assertEquals("198.51.100.2", source.currentIp());
        } finally { RequestContextHolder.resetRequestAttributes(); }
    }
}
