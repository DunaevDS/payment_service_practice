package ru.example.payment_service_practice.outbox;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Запись Transactional Outbox: событие, ожидающее публикации в Kafka, с числом попыток и ошибкой последней попытки.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    private UUID id;

    @Column(name = "aggregate_type", nullable = false, length = 64)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(nullable = false, length = 128)
    private String topic;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    /** Конструктор для JPA. */
    protected OutboxEvent() {
    }

    /** Создаёт новое неопубликованное событие outbox. */
    public OutboxEvent(UUID id, String aggregateType, UUID aggregateId, String eventType, String topic,
            String payload, Instant createdAt) {
        this.id = id;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.topic = topic;
        this.payload = payload;
        this.createdAt = createdAt;
        this.attempts = 0;
    }

    /** Отмечает событие опубликованным в Kafka. */
    public void markPublished(Instant now) {
        this.publishedAt = now;
        this.lastError = null;
    }

    /** Фиксирует неуспешную попытку публикации: увеличивает счётчик и сохраняет текст ошибки. */
    public void registerFailure(String error) {
        this.attempts += 1;
        this.lastError = error == null ? "unknown error" : error.substring(0, Math.min(error.length(), 2000));
        this.publishedAt = null;
    }

    /** Возвращает идентификатор события. */
    public UUID getId() {
        return id;
    }

    /** Возвращает тип агрегата. */
    public String getAggregateType() {
        return aggregateType;
    }

    /** Возвращает идентификатор агрегата (платежа). */
    public UUID getAggregateId() {
        return aggregateId;
    }

    /** Возвращает тип события. */
    public String getEventType() {
        return eventType;
    }

    /** Возвращает Kafka-топик события. */
    public String getTopic() {
        return topic;
    }

    /** Возвращает JSON-полезную нагрузку события. */
    public String getPayload() {
        return payload;
    }

    /** Возвращает время создания события. */
    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Возвращает время публикации или null, если событие ещё не опубликовано. */
    public Instant getPublishedAt() {
        return publishedAt;
    }

    /** Возвращает число неуспешных попыток публикации. */
    public int getAttempts() {
        return attempts;
    }

    /** Возвращает текст последней ошибки публикации. */
    public String getLastError() {
        return lastError;
    }
}
