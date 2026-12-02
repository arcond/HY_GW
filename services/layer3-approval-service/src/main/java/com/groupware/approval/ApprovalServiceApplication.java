package com.groupware.approval;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"com.groupware.approval", "com.groupware.authz"})
public class ApprovalServiceApplication {
    public static void main(String[] args) { SpringApplication.run(ApprovalServiceApplication.class, args); }
}
