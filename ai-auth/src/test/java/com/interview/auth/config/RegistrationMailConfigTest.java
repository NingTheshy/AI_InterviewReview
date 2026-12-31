package com.interview.auth.config;

import com.interview.auth.service.RegistrationCodeSender;
import com.interview.auth.service.impl.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import static org.assertj.core.api.Assertions.assertThat;

class RegistrationMailConfigTest {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({RegistrationMailProperties.class, RegistrationCodeProperties.class})
    static class PropertiesConfig { }

    ApplicationContextRunner runner(String... profiles) {
        return new ApplicationContextRunner().withInitializer(context -> context.getEnvironment().setActiveProfiles(profiles))
                .withUserConfiguration(PropertiesConfig.class, RegistrationMailConfig.class,
                        ConsoleRegistrationCodeSender.class, SmtpRegistrationCodeSender.class, TestRegistrationCodeSender.class);
    }

    @Test
    void developmentAndTestDoNotRequireOrCreateSmtpClient() {
        runner("dev").run(context -> {
            assertThat(context).hasSingleBean(RegistrationCodeSender.class).doesNotHaveBean("registrationMailSender");
            assertThat(context.getBean(RegistrationCodeSender.class)).isInstanceOf(ConsoleRegistrationCodeSender.class);
        });
        runner("test").run(context -> {
            assertThat(context).hasSingleBean(RegistrationCodeSender.class).doesNotHaveBean("registrationMailSender");
            assertThat(context.getBean(RegistrationCodeSender.class)).isInstanceOf(TestRegistrationCodeSender.class);
        });
    }

    @Test
    void missingProductionConfigFailsEvenWhenDevIsAlsoActive() {
        runner("prod", "dev").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage(
                    "生产邮件配置缺失: MAIL_HOST, MAIL_USERNAME, MAIL_PASSWORD, MAIL_FROM");
        });
    }

    @Test
    void emptyProxyConfigIsSafeAndInvalidProxyFailsStartup() {
        runner("dev").withPropertyValues("registration.code.trusted-proxies=").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RegistrationCodeProperties.class).getTrustedProxies()).isEmpty();
        });
        runner("dev").withPropertyValues("registration.code.trusted-proxies=not-an-ip").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void productionUsesOnlySmtpAndFiniteEncryptedTimeouts() {
        runner("prod", "dev").withPropertyValues("registration.mail.host=smtp.qq.com",
                "registration.mail.username=example@qq.com", "registration.mail.password=test-only-authorization",
                "registration.mail.from=example@qq.com").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(RegistrationCodeSender.class);
            assertThat(context.getBean(RegistrationCodeSender.class)).isInstanceOf(SmtpRegistrationCodeSender.class);
            var sender = (JavaMailSenderImpl)context.getBean("registrationMailSender");
            assertThat(sender.getPort()).isEqualTo(465);
            assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.ssl.enable", "true")
                    .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                    .containsEntry("mail.smtp.connectiontimeout", "5000")
                    .containsEntry("mail.smtp.timeout", "5000").containsEntry("mail.smtp.writetimeout", "5000")
                    .containsEntry("mail.debug", "false");
        });
    }
}
