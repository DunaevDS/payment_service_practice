package ru.example.payment_service_practice.payment.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/**
 * Запрос capture через корневой эндпоинт POST /capture с идентификатором платежа в теле.
 */
public record CapturePaymentRequest(
        @NotNull(message = "paymentId обязателен")
        UUID paymentId) {
}
