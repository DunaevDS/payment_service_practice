package ru.example.payment_service_practice.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Запрос регистрации нового пользователя.
 */
public record RegisterRequest(
        @NotBlank(message = "email обязателен")
        @Email(message = "email должен быть корректным")
        @Size(max = 255, message = "email не должен превышать 255 символов")
        String email,

        @NotBlank(message = "password обязателен")
        @Size(min = 8, max = 72, message = "password должен содержать от 8 до 72 символов")
        String password) {
}
