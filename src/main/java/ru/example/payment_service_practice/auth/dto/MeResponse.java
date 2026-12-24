package ru.example.payment_service_practice.auth.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * Ответ эндпоинта /me с данными текущего пользователя.
 */
public record MeResponse(UUID id, String email, String role, Instant createdAt) {
}
