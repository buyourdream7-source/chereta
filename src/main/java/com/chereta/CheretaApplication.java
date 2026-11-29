package com.chereta;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class CheretaApplication {
    public static void main(String[] args) {
        SpringApplication.run(CheretaApplication.class, args);
    }
}
