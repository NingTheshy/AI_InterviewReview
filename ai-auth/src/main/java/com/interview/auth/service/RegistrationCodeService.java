package com.interview.auth.service;

/** 注册验证码发送与一次性使用契约。 */
public interface RegistrationCodeService {
    void send(String email);
    /** 正确验证码仅占用一次，在数据库事务完成后按结果消费或释放。 */
    Ticket begin(String email, String code);
    void finish(Ticket ticket, boolean preserve);
    record Ticket(String email, String version, String owner) { }
}
