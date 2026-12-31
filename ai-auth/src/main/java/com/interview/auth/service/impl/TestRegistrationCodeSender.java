package com.interview.auth.service.impl;

import com.interview.auth.service.RegistrationCodeSender;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 测试环境默认不产生真实邮件或验证码日志，具体测试可注入可观测替身。 */
@Service
@Profile("test & !prod")
public class TestRegistrationCodeSender implements RegistrationCodeSender {
    @Override
    public void send(String email, String code, int ttlSeconds) {
        // 测试通道只表示模拟接受，状态管理仍由正常验证码业务执行。
    }
}
