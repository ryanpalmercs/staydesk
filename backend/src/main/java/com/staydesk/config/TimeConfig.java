package com.staydesk.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
public class TimeConfig {

    /**
     * The motel's local clock. Date rules (the cancellation window, early departure) are decided in
     * Brookfield's time zone, not the server's, and tests can supply a fixed clock.
     */
    @Bean
    public Clock propertyClock() {
        return Clock.system(ZoneId.of("America/Chicago"));
    }
}
