package ru.example.payment_service_practice.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Запрос выхода с указанием refresh-токена для инвалидации в Redis.
 */
public record LogoutRequest(
        @NotBlank(message = "refreshToken обязателен")
        String refreshToken) {
}
