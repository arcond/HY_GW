package com.groupware.mail;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"com.groupware.mail", "com.groupware.authz"})
public class MailServiceApplication {
    public static void main(String[] args) { SpringApplication.run(MailServiceApplication.class, args); }
}
