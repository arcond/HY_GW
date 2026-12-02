package com.groupware.board;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"com.groupware.board", "com.groupware.authz"})
public class BoardServiceApplication {
    public static void main(String[] args) { SpringApplication.run(BoardServiceApplication.class, args); }
}
