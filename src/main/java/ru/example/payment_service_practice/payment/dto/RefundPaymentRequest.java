package ru.example.payment_service_practice.payment.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Запрос полного возврата через корневой эндпоинт POST /refund.
 */
public record RefundPaymentRequest(
        @NotNull(message = "paymentId обязателен")
        UUID paymentId,

        @Size(max = 255, message = "reason не должен превышать 255 символов")
        String reason) {
}
