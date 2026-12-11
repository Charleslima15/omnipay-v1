package com.omnipay.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

// No default user and password: callers are identified by API key (see SecurityConfig).
@SpringBootApplication(scanBasePackages = "com.omnipay", exclude = UserDetailsServiceAutoConfiguration.class)
public class OmnipayApplication {

    public static void main(String[] args) {
        SpringApplication.run(OmnipayApplication.class, args);
    }
}
