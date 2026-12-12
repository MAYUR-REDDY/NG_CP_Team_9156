package com.billoryx;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class BilloryxApplication {
    public static void main(String[] args) {
        SpringApplication.run(BilloryxApplication.class, args);
    }
}
