package com.interview.auth.support;

import com.interview.auth.config.RegistrationCodeProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;

/** Redis 状态存储；所有有竞争关系的读写由同一个 Lua 脚本完成。 */
@Component
@RequiredArgsConstructor
public class RegistrationCodeStore {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>();
    static {
        SCRIPT.setLocation(new ClassPathResource("redis/registration-code.lua"));
        SCRIPT.setResultType(Long.class);
    }
    private final StringRedisTemplate redis;
    private final RegistrationCodeProperties properties;
    private Clock clock = Clock.systemUTC();

    /** 返回零表示成功占位，正数表示还需等待的秒数。 */
    public long reserveSend(String email, String ip, String attempt) {
        var now = clock.instant().atZone(ZoneId.of("Asia/Shanghai"));
        long dayTtl = Math.max(1, java.time.Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.getZone())).getSeconds());
        long hourTtl = Math.max(1, java.time.Duration.between(now, now.truncatedTo(ChronoUnit.HOURS).plusHours(1)).getSeconds());
        String prefix = properties.getKeyPrefix();
        List<String> keys = List.of(key(email, "cooldown"), key(email, "sending"),
                prefix + "email:" + digest(email) + ':' + now.toLocalDate(),
                prefix + "ip:" + digest(ip) + ':' + now.toLocalDate() + ':' + now.getHour(),
                prefix + "global:" + now.toLocalDate());
        return execute(keys, "reserve", attempt, properties.getCooldownSeconds(), properties.getSendLeaseSeconds(),
                properties.getEmailDailyLimit(), properties.getIpHourlyLimit(), properties.getGlobalDailyLimit(), dayTtl, hourTtl);
    }

    public boolean activate(String email, String attempt, String code) {
        return execute(List.of(key(email, "state"), key(email, "sending"), receipt(attempt)),
                "activate", attempt, digest(attempt + ':' + code), properties.getTtlSeconds()) == 1;
    }

    /** 命令响应丢失时按发送标识读回，不因后续重发改变当前码而误判历史激活结果。 */
    public boolean wasActivated(String attempt) {
        return Boolean.TRUE.equals(redis.hasKey(receipt(attempt)));
    }

    public void releaseSend(String email, String attempt) {
        execute(List.of(key(email, "sending")), "release-send", attempt);
    }

    public String version(String email) {
        Object version = redis.opsForHash().get(key(email, "state"), "version");
        return version == null ? null : version.toString();
    }

    /** 1=占用成功，-1=错误或过期，-2=正在注册，-3=输错次数耗尽。 */
    public long begin(String email, String version, String code, String owner) {
        return execute(List.of(key(email, "state")), "begin", version,
                digest(version + ':' + code), owner, properties.getMaxErrors());
    }

    public void finish(String email, String version, String owner, boolean preserve) {
        execute(List.of(key(email, "state")), "finish", version, owner, preserve ? "preserve" : "consume");
    }

    public String key(String email, String kind) {
        return properties.getKeyPrefix() + digest(email) + ':' + kind;
    }

    private String receipt(String attempt) { return properties.getKeyPrefix() + "receipt:" + attempt; }

    private long execute(List<String> keys, Object... values) {
        String[] args = java.util.Arrays.stream(values).map(String::valueOf).toArray(String[]::new);
        Long result = redis.execute(SCRIPT, keys, (Object[]) args);
        if (result == null) throw new IllegalStateException("Redis 未返回验证码状态结果");
        return result;
    }

    private static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
