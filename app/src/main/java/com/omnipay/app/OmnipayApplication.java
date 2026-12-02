package com.omnipay.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.omnipay")
public class OmnipayApplication {

    public static void main(String[] args) {
        SpringApplication.run(OmnipayApplication.class, args);
    }
}
