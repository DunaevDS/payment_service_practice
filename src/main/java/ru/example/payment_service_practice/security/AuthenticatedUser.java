package ru.example.payment_service_practice.security;

import java.util.UUID;

/**
 * Аутентифицированный пользователь, извлечённый из access-JWT и помещённый в SecurityContext.
 */
public record AuthenticatedUser(UUID id, String email, String role) {
}
