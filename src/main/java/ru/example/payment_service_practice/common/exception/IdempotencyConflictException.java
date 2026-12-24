package ru.example.payment_service_practice.common.exception;

/**
 * Исключение конфликта Idempotency-Key: ключ уже использован для другой операции или другого тела запроса.
 */
public class IdempotencyConflictException extends RuntimeException {

    /** Создаёт исключение с описанием конфликта идемпотентности. */
    public IdempotencyConflictException(String message) {
        super(message);
    }
}
