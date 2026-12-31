package com.interview.auth.service.impl;

import com.interview.auth.config.RegistrationMailProperties;
import com.interview.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** 本机 SMTP 协议替身验证真实邮件序列化、拒绝和响应超时，不发送外部邮件。 */
class SmtpRegistrationCodeSenderTest {
    @Test
    void sendsSinglePlainTextMessageWithoutLoggingCode() throws Exception {
        try (var smtp = new LocalSmtp(false, false)) {
            var sender = sender(smtp);
            var logger = (ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(SmtpRegistrationCodeSender.class);
            var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            appender.start(); logger.addAppender(appender);
            try {
                sender.send("recipient@example.com", "123456", 300);
                String message = smtp.messages.poll(3, TimeUnit.SECONDS);
                assertNotNull(message);
                assertTrue(message.contains("recipient@example.com"));
                // Jakarta Mail 会对中文正文进行编码，按 MIME 解析验证用户实际收到的正文。
                var mime = new jakarta.mail.internet.MimeMessage(jakarta.mail.Session.getInstance(new java.util.Properties()),
                        new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)));
                assertTrue(mime.getContent().toString().contains("123456"));
                assertTrue(mime.getContent().toString().contains("5 分钟"));
                assertEquals("AI 面试复盘系统－注册验证码", mime.getSubject());
                assertTrue(appender.list.stream().noneMatch(event -> event.getFormattedMessage().contains("123456")));
            } finally { logger.detachAppender(appender); appender.stop(); }
        }
    }

    @Test
    void providerRejectionIs502BusinessErrorAndIsNotRetried() throws Exception {
        try (var smtp = new LocalSmtp(true, false)) {
            assertEquals(1009, assertThrows(BusinessException.class, () -> sender(smtp).send("person@example.com", "123456", 300)).getCode());
            assertEquals(1, smtp.connections);
        }
    }

    @Test
    void acceptedDataWithLostResponseReportsUnconfirmedRatherThanRetrying() throws Exception {
        try (var smtp = new LocalSmtp(false, true)) {
            assertEquals(1010, assertThrows(BusinessException.class, () -> sender(smtp).send("person@example.com", "123456", 300)).getCode());
            assertNotNull(smtp.messages.poll(1, TimeUnit.SECONDS));
            assertEquals(1, smtp.connections);
        }
    }

    private SmtpRegistrationCodeSender sender(LocalSmtp smtp) {
        var mail = new JavaMailSenderImpl(); mail.setHost("127.0.0.1"); mail.setPort(smtp.server.getLocalPort());
        mail.getJavaMailProperties().setProperty("mail.smtp.timeout", "300");
        mail.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "1000");
        mail.getJavaMailProperties().setProperty("mail.smtp.writetimeout", "1000");
        var properties = new RegistrationMailProperties(); properties.setFrom("sender@example.com");
        return new SmtpRegistrationCodeSender(mail, properties);
    }

    static class LocalSmtp implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final Thread worker;
        volatile int connections;
        volatile Socket client;

        LocalSmtp(boolean reject, boolean loseResponse) throws IOException {
            worker = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    client = socket; connections++;
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    var out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                    reply(out, "220 localhost SMTP");
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("EHLO") || line.startsWith("HELO")) reply(out, "250 localhost");
                        else if (line.startsWith("MAIL") || line.startsWith("RCPT")) reply(out, reject ? "550 rejected" : "250 OK");
                        else if (line.equals("DATA")) {
                            reply(out, "354 continue"); StringBuilder text = new StringBuilder();
                            while ((line = reader.readLine()) != null && !line.equals(".")) text.append(line).append("\r\n");
                            messages.add(text.toString());
                            if (loseResponse) Thread.sleep(2000); else reply(out, "250 accepted");
                        } else if (line.equals("QUIT")) { reply(out, "221 bye"); break; }
                        else reply(out, "250 OK");
                    }
                } catch (Exception ignored) { /* 关闭测试服务或制造超时会中断连接。 */ }
            }, "local-smtp-test");
            worker.setDaemon(true); worker.start();
        }
        void reply(PrintWriter out, String text) { out.print(text + "\r\n"); out.flush(); }
        public void close() throws Exception {
            server.close(); if (client != null) client.close(); worker.interrupt(); worker.join(3000);
        }
    }
}
