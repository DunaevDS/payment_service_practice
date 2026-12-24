package ru.example.payment_service_practice.outbox;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Полезная нагрузка события платежа в Kafka.
 */
public record PaymentEvent(
        UUID eventId,
        String eventType,
        UUID paymentId,
        UUID userId,
        String status,
        BigDecimal amount,
        String currency,
        String description,
        String reason,
        Instant occurredAt) {
}
