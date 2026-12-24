package ru.example.payment_service_practice.auth.dto;

/**
 * Ответ с парой JWT-токенов и сроками их жизни в секундах.
 */
public record TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        long refreshExpiresIn) {
}
