package com.example.engineering;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class EngineeringApplication {
    public static void main(String[] args) {
        SpringApplication.run(EngineeringApplication.class, args);
    }
}
