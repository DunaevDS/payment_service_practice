package ru.example.payment_service_practice.audit;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Запись аудит-лога: кто, что и когда сделал, с дополнительными деталями в JSON.
 */
@Entity
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id")
    private UUID userId;

    @Column(nullable = false, length = 64)
    private String action;

    @Column(name = "entity_type", nullable = false, length = 64)
    private String entityType;

    @Column(name = "entity_id", length = 128)
    private String entityId;

    @Column(columnDefinition = "text")
    private String details;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Конструктор для JPA. */
    protected AuditLog() {
    }

    /** Создаёт новую запись аудит-лога с отметкой времени. */
    public AuditLog(UUID userId, String action, String entityType, String entityId, String details, Instant createdAt) {
        this.userId = userId;
        this.action = action;
        this.entityType = entityType;
        this.entityId = entityId;
        this.details = details;
        this.createdAt = createdAt;
    }

    /** Возвращает идентификатор записи. */
    public Long getId() {
        return id;
    }

    /** Возвращает идентификатор пользователя, выполнившего действие. */
    public UUID getUserId() {
        return userId;
    }

    /** Возвращает имя действия. */
    public String getAction() {
        return action;
    }

    /** Возвращает тип сущности действия. */
    public String getEntityType() {
        return entityType;
    }

    /** Возвращает идентификатор сущности действия. */
    public String getEntityId() {
        return entityId;
    }

    /** Возвращает JSON-детали действия. */
    public String getDetails() {
        return details;
    }

    /** Возвращает время создания записи. */
    public Instant getCreatedAt() {
        return createdAt;
    }
}
