package ru.example.payment_service_practice.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/**
 * Запрос входа по email и паролю.
 */
public record LoginRequest(
        @NotBlank(message = "email обязателен")
        @Email(message = "email должен быть корректным")
        String email,

        @NotBlank(message = "password обязателен")
        String password) {
}
