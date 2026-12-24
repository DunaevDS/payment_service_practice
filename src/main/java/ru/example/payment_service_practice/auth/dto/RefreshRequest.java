package ru.example.payment_service_practice.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Запрос обновления пары токенов по refresh-токену.
 */
public record RefreshRequest(
        @NotBlank(message = "refreshToken обязателен")
        String refreshToken) {
}
