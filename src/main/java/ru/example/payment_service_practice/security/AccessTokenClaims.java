package ru.example.payment_service_practice.security;

import java.time.Instant;
import java.util.UUID;

/**
 * Проверенные claims access-токена.
 */
public record AccessTokenClaims(UUID userId, String email, String role, String jti, Instant expiresAt) {
}
