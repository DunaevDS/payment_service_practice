package ru.example.payment_service_practice.security;

import java.time.Instant;
import java.util.UUID;

/**
 * Проверенные claims refresh-токена: владелец, jti для Redis и срок действия.
 */
public record RefreshClaims(UUID userId, String jti, Instant expiresAt) {
}
