package ru.example.payment_service_practice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Точка входа Payment Service: платежи, идемпотентность, outbox, JWT-аутентификация и наблюдаемость.
 * Почему так: Java 21 LTS и Spring Boot 3.5 дают зрелый стек; PostgreSQL выбран из-за ON CONFLICT и FOR UPDATE SKIP LOCKED,
 * а схема управляется Flyway при ddl-auto=validate, чтобы Hibernate не менял её неявно.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class PaymentServicePracticeApplication {

    /**
     * Запускает Spring Boot приложение.
     *
     * @param args аргументы командной строки
     */
    public static void main(String[] args) {
        SpringApplication.run(PaymentServicePracticeApplication.class, args);
    }
}
