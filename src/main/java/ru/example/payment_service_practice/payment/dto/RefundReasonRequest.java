package ru.example.payment_service_practice.payment.dto;

import jakarta.validation.constraints.Size;

/**
 * Необязательное тело запроса возврата для эндпоинта POST /payments/{id}/refund.
 */
public record RefundReasonRequest(
        @Size(max = 255, message = "reason не должен превышать 255 символов")
        String reason) {
}
