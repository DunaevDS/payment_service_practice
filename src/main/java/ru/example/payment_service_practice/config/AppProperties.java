package ru.example.payment_service_practice.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Типизированная конфигурация приложения: JWT, Transactional Outbox и settlement.
 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private final Jwt jwt = new Jwt();
    private final Outbox outbox = new Outbox();
    private final Settlement settlement = new Settlement();

    /** Возвращает настройки JWT. */
    public Jwt getJwt() {
        return jwt;
    }

    /** Возвращает настройки Transactional Outbox. */
    public Outbox getOutbox() {
        return outbox;
    }

    /** Возвращает настройки фонового settlement-процесса. */
    public Settlement getSettlement() {
        return settlement;
    }

    /** Настройки выпуска и проверки JWT. */
    public static class Jwt {
        private String secret;
        private String issuer = "payment-service";
        private Duration accessTtl = Duration.ofMinutes(15);
        private Duration refreshTtl = Duration.ofDays(7);

        /** Возвращает секрет HMAC для подписи JWT. */
        public String getSecret() {
            return secret;
        }

        /** Задаёт секрет HMAC для подписи JWT. */
        public void setSecret(String secret) {
            this.secret = secret;
        }

        /** Возвращает issuer JWT. */
        public String getIssuer() {
            return issuer;
        }

        /** Задаёт issuer JWT. */
        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        /** Возвращает время жизни access-токена. */
        public Duration getAccessTtl() {
            return accessTtl;
        }

        /** Задаёт время жизни access-токена. */
        public void setAccessTtl(Duration accessTtl) {
            this.accessTtl = accessTtl;
        }

        /** Возвращает время жизни refresh-токена. */
        public Duration getRefreshTtl() {
            return refreshTtl;
        }

        /** Задаёт время жизни refresh-токена. */
        public void setRefreshTtl(Duration refreshTtl) {
            this.refreshTtl = refreshTtl;
        }
    }

    /** Настройки публикации событий из outbox в Kafka. */
    public static class Outbox {
        private String topic = "payment-events";
        private long pollIntervalMs = 500;
        private int batchSize = 50;
        private long sendTimeoutMs = 10_000;

        /** Возвращает имя Kafka-топика для событий платежей. */
        public String getTopic() {
            return topic;
        }

        /** Задаёт имя Kafka-топика для событий платежей. */
        public void setTopic(String topic) {
            this.topic = topic;
        }

        /** Возвращает интервал опроса outbox в миллисекундах. */
        public long getPollIntervalMs() {
            return pollIntervalMs;
        }

        /** Задаёт интервал опроса outbox в миллисекундах. */
        public void setPollIntervalMs(long pollIntervalMs) {
            this.pollIntervalMs = pollIntervalMs;
        }

        /** Возвращает размер батча outbox. */
        public int getBatchSize() {
            return batchSize;
        }

        /** Задаёт размер батча outbox. */
        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        /** Возвращает таймаут ожидания подтверждения Kafka. */
        public long getSendTimeoutMs() {
            return sendTimeoutMs;
        }

        /** Задаёт таймаут ожидания подтверждения Kafka. */
        public void setSendTimeoutMs(long sendTimeoutMs) {
            this.sendTimeoutMs = sendTimeoutMs;
        }
    }

    /** Настройки перевода платежей в статус SETTLED. */
    public static class Settlement {
        private Duration delay = Duration.ofSeconds(30);
        private long pollIntervalMs = 1_000;
        private int batchSize = 100;

        /** Возвращает задержку после capture перед settlement. */
        public Duration getDelay() {
            return delay;
        }

        /** Задаёт задержку после capture перед settlement. */
        public void setDelay(Duration delay) {
            this.delay = delay;
        }

        /** Возвращает интервал запуска settlement-процесса. */
        public long getPollIntervalMs() {
            return pollIntervalMs;
        }

        /** Задаёт интервал запуска settlement-процесса. */
        public void setPollIntervalMs(long pollIntervalMs) {
            this.pollIntervalMs = pollIntervalMs;
        }

        /** Возвращает размер батча платежей для settlement. */
        public int getBatchSize() {
            return batchSize;
        }

        /** Задаёт размер батча платежей для settlement. */
        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }
}
