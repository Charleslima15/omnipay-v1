package com.omnipay.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.omnipay")
@EnableScheduling
public class OmnipayApplication {

    public static void main(String[] args) {
        SpringApplication.run(OmnipayApplication.class, args);
    }
}
