package com.interview.auth.service.impl;

import com.interview.auth.config.RegistrationCodeProperties;
import com.interview.auth.service.RegistrationCodeSender;
import com.interview.auth.service.RegistrationCodeService;
import com.interview.auth.support.RegistrationCodeStore;
import com.interview.auth.support.RegistrationRequestSource;
import com.interview.common.constant.ErrorCode;
import com.interview.common.exception.BusinessException;
import com.interview.common.exception.RetryableBusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import jakarta.mail.internet.InternetAddress;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

/** 同步发送、原子激活和注册占用的编排，所有失败均拒绝绕过验证码。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RegistrationCodeServiceImpl implements RegistrationCodeService {
    private final RegistrationCodeStore store;
    private final RegistrationCodeSender sender;
    private final RegistrationCodeProperties properties;
    private final RegistrationRequestSource requestSource;
    private final SecureRandom random = new SecureRandom();

    @Override
    public void send(String email) {
        String normalized = normalizeEmail(email);
        String attempt = UUID.randomUUID().toString();
        try {
            // 1. 原子预占发送量与冷却；预占结果不确定时绝不调用 SMTP。
            long wait = store.reserveSend(normalized, requestSource.currentIp(), attempt);
            if (wait > 0) throw new RetryableBusinessException(ErrorCode.VERIFY_CODE_FREQUENT.getCode(),
                    "验证码发送受限，请在 " + wait + " 秒后重试", wait);
        } catch (BusinessException e) { throw e; }
        catch (RuntimeException e) { throw unavailable(); }
        try {
            // 2. 新码只有通道明确成功后才激活，旧码不会因尝试发信而提前失效。
            String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
            sender.send(normalized, code, properties.getTtlSeconds());
            try {
                if (!store.activate(normalized, attempt, code)) throw unconfirmed();
            } catch (RuntimeException e) {
                // 3. Redis 响应丢失时读回本轮标识，不能盲目恢复旧码或重复发送邮件。
                try { if (store.wasActivated(attempt)) return; }
                catch (RuntimeException ignored) { /* 依赖不可用时只报告未确认，不猜测实际状态。 */ }
                throw unconfirmed();
            }
        } catch (BusinessException e) {
            throw new RetryableBusinessException(e.getCode(), e.getMessage(), properties.getCooldownSeconds());
        } catch (RuntimeException e) { throw unconfirmed(); }
        finally {
            try { store.releaseSend(normalized, attempt); }
            catch (RuntimeException e) { log.warn("验证码发送占位清理未确认，等待租约自然过期"); }
        }
    }

    @Override
    public Ticket begin(String email, String code) {
        String normalized = normalizeEmail(email);
        if (code == null || !code.matches("[0-9]{6}")) throw invalid();
        try {
            String version = store.version(normalized);
            if (version == null) throw invalid();
            String owner = UUID.randomUUID().toString();
            long state = store.begin(normalized, version, code, owner);
            if (state == -3) throw new BusinessException(ErrorCode.VERIFY_CODE_EXHAUSTED.getCode(), ErrorCode.VERIFY_CODE_EXHAUSTED.getMessage());
            if (state == -2) throw new RetryableBusinessException(ErrorCode.REGISTRATION_UNAVAILABLE.getCode(), "注册正在处理中，请稍后重试", 5);
            if (state != 1) throw invalid();
            return new Ticket(normalized, version, owner);
        } catch (BusinessException e) { throw e; }
        catch (RuntimeException e) { throw unavailable(); }
    }

    @Override
    public void finish(Ticket ticket, boolean preserve) {
        // 只有用户名冲突允许释放占用，所有操作绑定版本与所有者，不能删除后来的新验证码。
        try { store.finish(ticket.email(), ticket.version(), ticket.owner(), preserve); }
        catch (RuntimeException e) {
            // 保持占用即为拒绝再次使用；数据库提交后不能因清理失败恢复验证码或回滚账号。
            log.warn("注册验证码结束状态未确认，保留不可复用占用直至自然过期");
        }
    }

    public static String normalizeEmail(String email) {
        String value = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        try {
            var address = new InternetAddress(value, true);
            address.validate();
            if (value.length() > 100 || !value.contains("@") || !value.equals(address.getAddress())
                    || value.contains("\r") || value.contains("\n")) throw new IllegalArgumentException();
            return value;
        } catch (Exception e) { throw new BusinessException(ErrorCode.EMAIL_FORMAT_ERROR.getCode(), ErrorCode.EMAIL_FORMAT_ERROR.getMessage()); }
    }

    private BusinessException invalid() { return new BusinessException(ErrorCode.VERIFY_CODE_ERROR.getCode(), ErrorCode.VERIFY_CODE_ERROR.getMessage()); }
    private BusinessException unavailable() { return new BusinessException(ErrorCode.REGISTRATION_UNAVAILABLE.getCode(), "注册服务暂不可用，请稍后重试"); }
    private BusinessException unconfirmed() { return new RetryableBusinessException(ErrorCode.MAIL_SEND_UNCONFIRMED.getCode(), ErrorCode.MAIL_SEND_UNCONFIRMED.getMessage(), properties.getCooldownSeconds()); }
}
