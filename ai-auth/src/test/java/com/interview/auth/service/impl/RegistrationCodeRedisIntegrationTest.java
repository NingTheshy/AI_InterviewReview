package com.interview.auth.service.impl;

import com.interview.auth.config.RegistrationCodeProperties;
import com.interview.auth.service.RegistrationCodeSender;
import com.interview.auth.support.RegistrationCodeStore;
import com.interview.auth.support.RegistrationRequestSource;
import com.interview.common.exception.BusinessException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用独立 Redis 进程验证真实 Lua 语义，不连接或清理应用数据库。 */
class RegistrationCodeRedisIntegrationTest {
    @TempDir static Path directory;
    static Process process;
    static LettuceConnectionFactory factory;
    static StringRedisTemplate redis;
    RegistrationCodeProperties properties;
    RegistrationCodeStore store;
    RegistrationCodeSender sender;
    RegistrationCodeServiceImpl service;
    static final String EMAIL = "person@example.com";

    @BeforeAll
    static void startRedis() throws Exception {
        String executable = System.getenv("REDIS_TEST_EXECUTABLE");
        if (executable == null) executable = java.nio.file.Files.exists(Path.of("D:/Redis/redis-server-bin.exe"))
                ? "D:/Redis/redis-server-bin.exe" : "redis-server";
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        String password = UUID.randomUUID().toString();
        process = new ProcessBuilder(executable, "--bind", "127.0.0.1", "--port", String.valueOf(port),
                "--save", "", "--appendonly", "no", "--requirepass", password)
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(directory.resolve("redis.log").toFile()).start();
        var config = new RedisStandaloneConfiguration("127.0.0.1", port);
        config.setPassword(password);
        factory = new LettuceConnectionFactory(config); factory.afterPropertiesSet(); factory.start();
        redis = new StringRedisTemplate(factory); redis.afterPropertiesSet();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            try (var connection = factory.getConnection()) { assertEquals("PONG", connection.ping()); break; }
            catch (RuntimeException e) {
                if (System.nanoTime() > deadline) throw e;
                Thread.sleep(50);
            }
        }
    }

    @AfterAll
    static void stopRedis() throws Exception {
        if (factory != null) factory.destroy();
        if (process != null) { process.destroy(); if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(); }
    }

    @BeforeEach
    void setup() {
        properties = new RegistrationCodeProperties();
        properties.setKeyPrefix("test:" + UUID.randomUUID() + ':');
        store = new RegistrationCodeStore(redis, properties);
        sender = mock(RegistrationCodeSender.class);
        var source = mock(RegistrationRequestSource.class);
        when(source.currentIp()).thenReturn("192.0.2.1");
        service = new RegistrationCodeServiceImpl(store, sender, properties, source);
    }

    String active(String email, String code) {
        String attempt = UUID.randomUUID().toString();
        redis.delete(store.key(email, "cooldown"));
        assertEquals(0, store.reserveSend(email, UUID.randomUUID().toString(), attempt));
        assertTrue(store.activate(email, attempt, code));
        return attempt;
    }

    @Test
    void resendInvalidatesOldCodeAndErrorsDoNotExtendTtl() {
        active(EMAIL, "123456");
        var old = service.begin(EMAIL, "123456"); service.finish(old, true);
        active(EMAIL, "654321");
        redis.expire(store.key(EMAIL, "state"), Duration.ofSeconds(15));
        assertEquals(1006, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "123456")).getCode());
        assertTrue(redis.getExpire(store.key(EMAIL, "state")) <= 15);
        var current = service.begin(EMAIL, "654321");
        // 旧回调既不能消费新码，也不能释放新版本的注册占用。
        service.finish(old, false); service.finish(old, true);
        assertEquals(1012, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "654321")).getCode());
        service.finish(current, false);
        assertEquals(1006, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "654321")).getCode());
    }

    @Test
    void fifthWrongAttemptExpiresCodeAndSuccessfulResendResetsErrors() {
        active(EMAIL, "123456");
        for (int i = 0; i < 4; i++) assertEquals(1006, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "000000")).getCode());
        assertEquals(1011, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "000000")).getCode());
        assertFalse(Boolean.TRUE.equals(redis.hasKey(store.key(EMAIL, "state"))));
        active(EMAIL, "654321");
        assertEquals("0", redis.opsForHash().get(store.key(EMAIL, "state"), "errors"));
        assertNotNull(service.begin(EMAIL, "654321"));
    }

    @Test
    void expiryAndUsernameConflictPreserveOriginalLifetime() throws Exception {
        active(EMAIL, "123456");
        redis.expire(store.key(EMAIL, "state"), Duration.ofSeconds(10));
        var ticket = service.begin(EMAIL, "123456"); service.finish(ticket, true);
        assertTrue(redis.getExpire(store.key(EMAIL, "state")) <= 10);
        var retry = service.begin(EMAIL, "123456");
        redis.expire(store.key(EMAIL, "state"), Duration.ofMillis(1));
        Thread.sleep(20);
        service.finish(retry, true);
        assertEquals(1006, assertThrows(BusinessException.class, () -> service.begin(EMAIL, "123456")).getCode());
    }

    @Test
    void failedSendKeepsOldCodeCooldownAndDailyQuota() {
        properties.setEmailDailyLimit(2);
        active(EMAIL, "123456");
        redis.delete(store.key(EMAIL, "cooldown"));
        doThrow(new BusinessException(1009, "发送失败")).when(sender).send(anyString(), anyString(), anyInt());
        assertEquals(1009, assertThrows(BusinessException.class, () -> service.send(EMAIL)).getCode());
        assertEquals(1007, assertThrows(BusinessException.class, () -> service.send(EMAIL)).getCode());
        assertTrue(redis.getExpire(store.key(EMAIL, "cooldown")) > 0);
        var old = service.begin(EMAIL, "123456"); service.finish(old, true);
        redis.delete(store.key(EMAIL, "cooldown"));
        assertEquals(1007, assertThrows(BusinessException.class, () -> service.send(EMAIL)).getCode());
        verify(sender, times(1)).send(anyString(), anyString(), anyInt());
    }

    @Test
    void quotasAndCalendarBoundariesUseShanghaiTime() {
        properties.setIpHourlyLimit(1);
        ReflectionTestUtils.setField(store, "clock", Clock.fixed(Instant.parse("2026-12-30T15:59:50Z"), ZoneOffset.UTC));
        assertEquals(0, store.reserveSend(EMAIL, "shared", "a"));
        assertTrue(store.reserveSend("another@example.com", "shared", "b") > 0);
        long wait = store.reserveSend("third@example.com", "shared", "c");
        assertTrue(wait > 0 && wait <= 10);
        ReflectionTestUtils.setField(store, "clock", Clock.fixed(Instant.parse("2026-12-30T16:00:01Z"), ZoneOffset.UTC));
        assertEquals(0, store.reserveSend("another@example.com", "shared", "d"));
        properties.setGlobalDailyLimit(1);
        assertTrue(store.reserveSend("global@example.com", "other", "e") > 0);
    }

    @Test
    void concurrentSendAndRegistrationHaveSingleWinner() throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Long>> sends = new ArrayList<>();
            for (int i = 0; i < 16; i++) sends.add(() -> store.reserveSend(EMAIL, "same", UUID.randomUUID().toString()));
            assertEquals(1, executor.invokeAll(sends).stream().filter(f -> { try { return f.get() == 0; } catch (Exception e) { throw new RuntimeException(e); } }).count());
            // 使用同一进程中的另一邮箱，验证正确码也不能并发占用两次。
            String version = active("register@example.com", "123456");
            List<Callable<Long>> registrations = new ArrayList<>();
            for (int i = 0; i < 16; i++) registrations.add(() -> store.begin("register@example.com", version, "123456", UUID.randomUUID().toString()));
            assertEquals(1, executor.invokeAll(registrations).stream().filter(f -> { try { return f.get() == 1; } catch (Exception e) { throw new RuntimeException(e); } }).count());
        } finally { executor.shutdownNow(); }
    }

    @Test
    void expiredSendingOwnerCannotActivateOrReleaseNewAttemptAndBusyCodeIsNotOverwritten() {
        assertEquals(0, store.reserveSend(EMAIL, "ip", "old"));
        redis.delete(List.of(store.key(EMAIL, "cooldown"), store.key(EMAIL, "sending")));
        assertEquals(0, store.reserveSend(EMAIL, "ip", "new"));
        store.releaseSend(EMAIL, "old");
        assertFalse(store.activate(EMAIL, "old", "123456"));
        assertTrue(store.activate(EMAIL, "new", "654321"));
        assertTrue(store.wasActivated("new"));
        var ticket = service.begin(EMAIL, "654321");
        redis.delete(store.key(EMAIL, "cooldown"));
        assertEquals(0, store.reserveSend(EMAIL, "ip", "later"));
        assertFalse(store.activate(EMAIL, "later", "111111"));
        service.finish(ticket, true);
        assertNotNull(service.begin(EMAIL, "654321"));
    }
}
