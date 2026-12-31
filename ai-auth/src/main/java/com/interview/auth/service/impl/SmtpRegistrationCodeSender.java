package com.interview.auth.service.impl;

import com.interview.auth.config.RegistrationMailProperties;
import com.interview.auth.service.RegistrationCodeSender;
import com.interview.common.constant.ErrorCode;
import com.interview.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/** 生产 SMTP 发送器：不自动重试，也不记录正文、收件地址或授权码。 */
@Service
@Profile("prod")
public class SmtpRegistrationCodeSender implements RegistrationCodeSender {
    private final JavaMailSender sender;
    private final RegistrationMailProperties properties;

    public SmtpRegistrationCodeSender(@Qualifier("registrationMailSender") JavaMailSender sender,
                                      RegistrationMailProperties properties) {
        this.sender = sender;
        this.properties = properties;
    }

    @Override
    public void send(String email, String code, int ttlSeconds) {
        try {
            // 1. 使用纯文本和独立收件人，不把用户输入拼接到邮件头或 HTML。
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(properties.getFrom(), properties.getFromName());
            helper.setTo(email);
            helper.setSubject("AI 面试复盘系统－注册验证码");
            helper.setText("你的注册验证码为：" + code + "\n有效期为 " + ttlSeconds / 60 + " 分钟。\n"
                    + "重新获取成功后，请使用最近一次成功申请的验证码。"
                    + "若页面提示发送失败或结果未确认，请按页面提示稍后重新获取。\n"
                    + "请勿向他人提供验证码。如非本人操作，请忽略本邮件。", false);
            // 2. SMTP 接受后才允许业务层激活验证码；超时结果不能作为未投递的证明。
            sender.send(message);
        } catch (MailException e) {
            ErrorCode error = hasTransportUncertainty(e) ? ErrorCode.MAIL_SEND_UNCONFIRMED : ErrorCode.MAIL_SEND_FAILED;
            throw new BusinessException(error.getCode(), error.getMessage());
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.MAIL_SEND_FAILED.getCode(), ErrorCode.MAIL_SEND_FAILED.getMessage());
        }
    }

    private boolean hasTransportUncertainty(Throwable failure) {
        // JavaMail 将单封邮件异常保存在 failedMessages/nextException，不能只检查 cause 链。
        var pending = new java.util.ArrayDeque<Throwable>();
        var visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) continue;
            if (current instanceof java.io.IOException) return true;
            if (current.getCause() != null) pending.add(current.getCause());
            if (current instanceof jakarta.mail.MessagingException mail && mail.getNextException() != null) {
                pending.add(mail.getNextException());
            }
            if (current instanceof MailSendException mail) pending.addAll(mail.getFailedMessages().values());
        }
        return false;
    }
}
