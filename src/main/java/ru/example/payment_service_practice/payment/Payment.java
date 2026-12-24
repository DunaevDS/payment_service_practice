package ru.example.payment_service_practice.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Платёж: сумма в BigDecimal, валюта, состояние state machine, владелец и временные отметки этапов.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    private UUID id;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PaymentStatus status;

    @Column(length = 255)
    private String description;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "authorized_at")
    private Instant authorizedAt;

    @Column(name = "captured_at")
    private Instant capturedAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    /** Конструктор для JPA. */
    protected Payment() {
    }

    /** Создаёт новый платёж в состоянии CREATED с нормализованной суммой. */
    public Payment(BigDecimal amount, String currency, String description, UUID createdBy, Instant now) {
        this.id = UUID.randomUUID();
        this.amount = amount;
        this.currency = currency;
        this.description = description;
        this.createdBy = createdBy;
        this.status = PaymentStatus.CREATED;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * Переводит платёж в целевое состояние, проверяя переход через state machine и проставляя отметку времени этапа.
     */
    public void transitionTo(PaymentStatus target, Instant now) {
        PaymentStateMachine.ensureAllowed(status, target);
        this.status = target;
        this.updatedAt = now;
        switch (target) {
            case AUTHORIZED -> this.authorizedAt = now;
            case CAPTURED -> this.capturedAt = now;
            case SETTLED -> this.settledAt = now;
            case REFUNDED -> this.refundedAt = now;
            default -> {
                // Для CREATED отдельная отметка не требуется.
            }
        }
    }

    /** Возвращает идентификатор платежа. */
    public UUID getId() {
        return id;
    }

    /** Возвращает нормализованную сумму платежа. */
    public BigDecimal getAmount() {
        return amount;
    }

    /** Возвращает ISO-код валюты. */
    public String getCurrency() {
        return currency;
    }

    /** Возвращает текущее состояние платежа. */
    public PaymentStatus getStatus() {
        return status;
    }

    /** Возвращает описание платежа. */
    public String getDescription() {
        return description;
    }

    /** Возвращает идентификатор владельца платежа. */
    public UUID getCreatedBy() {
        return createdBy;
    }

    /** Возвращает время создания платежа. */
    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Возвращает время последнего изменения платежа. */
    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /** Возвращает время авторизации платежа. */
    public Instant getAuthorizedAt() {
        return authorizedAt;
    }

    /** Возвращает время capture платежа. */
    public Instant getCapturedAt() {
        return capturedAt;
    }

    /** Возвращает время settlement платежа. */
    public Instant getSettledAt() {
        return settledAt;
    }

    /** Возвращает время возврата платежа. */
    public Instant getRefundedAt() {
        return refundedAt;
    }
}
