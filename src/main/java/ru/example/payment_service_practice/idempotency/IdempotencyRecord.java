package ru.example.payment_service_practice.idempotency;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Сохранённый результат идемпотентной операции: ключ, отпечаток запроса и сериализованный HTTP-ответ.
 */
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true)
    private UUID idempotencyKey;

    @Column(nullable = false, length = 64)
    private String operation;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "response_status")
    private Integer responseStatus;

    @Column(name = "response_body", columnDefinition = "text")
    private String responseBody;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Конструктор для JPA. */
    protected IdempotencyRecord() {
    }

    /** Возвращает идентификатор записи. */
    public Long getId() {
        return id;
    }

    /** Возвращает Idempotency-Key. */
    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    /** Возвращает имя операции. */
    public String getOperation() {
        return operation;
    }

    /** Возвращает SHA-256 отпечаток запроса. */
    public String getRequestHash() {
        return requestHash;
    }

    /** Возвращает сохранённый HTTP-статус ответа. */
    public Integer getResponseStatus() {
        return responseStatus;
    }

    /** Возвращает сохранённое JSON-тело ответа. */
    public String getResponseBody() {
        return responseBody;
    }

    /** Возвращает время создания записи. */
    public Instant getCreatedAt() {
        return createdAt;
    }
}
