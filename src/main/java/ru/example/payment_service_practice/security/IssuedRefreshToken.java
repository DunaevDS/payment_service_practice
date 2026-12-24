package ru.example.payment_service_practice.security;

import java.time.Instant;

/**
 * Выпущенный refresh-токен вместе с jti и временем истечения для сохранения в Redis.
 */
public record IssuedRefreshToken(String token, String jti, Instant expiresAt) {
}
