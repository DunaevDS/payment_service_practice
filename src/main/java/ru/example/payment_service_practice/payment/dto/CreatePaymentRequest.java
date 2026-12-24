package ru.example.payment_service_practice.payment.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Запрос создания платежа.
 */
public record CreatePaymentRequest(
        @NotNull(message = "amount обязателен")
        @DecimalMin(value = "0.0001", message = "amount должен быть больше нуля")
        @Digits(integer = 15, fraction = 6, message = "amount имеет недопустимую точность")
        BigDecimal amount,

        @NotBlank(message = "currency обязательна")
        @Pattern(regexp = "[A-Za-z]{3}", message = "currency должен быть ISO-кодом из трёх букв")
        String currency,

        @Size(max = 255, message = "description не должен превышать 255 символов")
        String description) {
}
