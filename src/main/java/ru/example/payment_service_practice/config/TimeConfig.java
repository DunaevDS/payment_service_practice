package ru.example.payment_service_practice.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Конфигурация общего источника времени: позволяет подменять часы в unit-тестах.
 */
@Configuration
public class TimeConfig {

    /** Создаёт системные UTC-часы для JWT и доменных операций. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
