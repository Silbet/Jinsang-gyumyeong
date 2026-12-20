package com.jinsang.auth;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "jg.auth.reset.mail.enabled", havingValue = "true")
class PasswordResetSmtpConfiguration {

    @Bean
    PasswordResetDelivery smtpPasswordResetDelivery(Environment env) {
        String prefix = "jg.auth.reset.mail.";
        required(env, "jg.auth.reset.base-url");
        String host = required(env, prefix + "host");
        int port = env.getProperty(prefix + "port", Integer.class, 0);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Password reset SMTP port is missing or invalid");
        }
        String from = validatedAddress(required(env, prefix + "from"));
        String security = required(env, prefix + "security").toLowerCase(Locale.ROOT);
        boolean local = switch (security) {
            case "local" -> true;
            case "starttls", "tls" -> false;
            default -> throw new IllegalArgumentException("Password reset SMTP security is invalid");
        };

        var smtp = new JavaMailSenderImpl();
        smtp.setHost(host);
        smtp.setPort(port);
        smtp.setDefaultEncoding(StandardCharsets.UTF_8.name());
        var settings = smtp.getJavaMailProperties();
        settings.setProperty("mail.smtp.connectiontimeout", "3000");
        settings.setProperty("mail.smtp.timeout", "5000");
        settings.setProperty("mail.smtp.writetimeout", "5000");
        settings.setProperty("mail.smtp.sendpartial", "false");
        settings.setProperty("mail.smtp.quitwait", "false");
        settings.setProperty("mail.debug", "false");
        if (local) {
            if (!(host.equals("127.0.0.1") || host.equals("::1"))) {
                throw new IllegalArgumentException("Local password reset SMTP requires a loopback IP");
            }
        } else {
            smtp.setUsername(required(env, prefix + "username"));
            smtp.setPassword(required(env, prefix + "password"));
            settings.setProperty("mail.smtp.auth", "true");
            settings.setProperty("mail.smtp.ssl.checkserveridentity", "true");
            if (security.equals("tls")) {
                settings.setProperty("mail.smtp.ssl.enable", "true");
            } else {
                settings.setProperty("mail.smtp.starttls.enable", "true");
                settings.setProperty("mail.smtp.starttls.required", "true");
            }
        }
        return (recipient, resetUrl) -> {
            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(validatedAddress(recipient));
            message.setSubject("[진상규명] 비밀번호 재설정 안내");
            message.setText("""
                    비밀번호를 재설정하려면 아래 링크를 열어 주세요.
                    이 링크는 15분 동안 한 번만 사용할 수 있어요.

                    %s

                    직접 요청하지 않았다면 이 메일을 무시해도 돼요.
                    """.formatted(resetUrl));
            smtp.send(message);
        };
    }

    private static String required(Environment env, String name) {
        String value = env.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing password reset SMTP setting: " + name);
        }
        return value;
    }

    private static String validatedAddress(String value) {
        try {
            var address = new InternetAddress(value, true);
            address.validate();
            if (Objects.equals(value, address.getAddress()) && address.getPersonal() == null
                    && value.indexOf('@') > 0 && !value.contains("\r") && !value.contains("\n")) {
                return address.getAddress();
            }
        } catch (AddressException invalid) {
            // No invalid input is included in the exception sent to the caller.
        }
        throw new IllegalArgumentException("Invalid password reset email address");
    }
}
