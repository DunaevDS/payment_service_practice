package ru.example.payment_service_practice.payment.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import ru.example.payment_service_practice.payment.MoneyNormalizer;
import ru.example.payment_service_practice.payment.Payment;
import ru.example.payment_service_practice.payment.PaymentStatus;

/**
 * Ответ API с текущим снимком платежа.
 */
public record PaymentResponse(
        UUID id,
        PaymentStatus status,
        BigDecimal amount,
        String currency,
        String description,
        Instant createdAt,
        Instant updatedAt,
        Instant authorizedAt,
        Instant capturedAt,
        Instant settledAt,
        Instant refundedAt) {

    /** Создаёт ответ из сущности платежа, приводя сумму к масштабу валюты для отображения. */
    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
                payment.getId(),
                payment.getStatus(),
                MoneyNormalizer.normalizeAmount(payment.getAmount(), payment.getCurrency()),
                payment.getCurrency(),
                payment.getDescription(),
                payment.getCreatedAt(),
                payment.getUpdatedAt(),
                payment.getAuthorizedAt(),
                payment.getCapturedAt(),
                payment.getSettledAt(),
                payment.getRefundedAt());
    }
}
