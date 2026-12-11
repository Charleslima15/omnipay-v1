package com.omnipay.app;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Background jobs run unless switched off, as the tests do so that nothing happens behind their back. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "omnipay.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {
}