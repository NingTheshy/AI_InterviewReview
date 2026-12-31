package com.interview.auth.service.impl;

import com.interview.auth.service.RegistrationCodeSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 仅开发环境输出验证码；即便同时激活 dev 和 prod，也不会创建该实现。 */
@Slf4j
@Service
@Profile("dev & !prod & !test")
public class ConsoleRegistrationCodeSender implements RegistrationCodeSender {
    @Override
    public void send(String email, String code, int ttlSeconds) {
        log.info("[仅开发环境] 注册验证码: email={}, code={}, ttl={}s", email, code, ttlSeconds);
    }
}
