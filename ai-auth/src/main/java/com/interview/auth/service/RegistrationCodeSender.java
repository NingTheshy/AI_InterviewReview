package com.interview.auth.service;

/** 注册验证码发送通道，业务层不依赖具体邮件协议。 */
public interface RegistrationCodeSender {
    /** 发送成功仅表示通道接受请求，不保证邮件已进入收件箱。 */
    void send(String email, String code, int ttlSeconds);
}
