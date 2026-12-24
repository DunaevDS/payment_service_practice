package ru.example.payment_service_practice.common.exception;

/**
 * Исключение недействительного, просроченного или отозванного JWT/refresh-токена.
 */
public class InvalidTokenException extends RuntimeException {

    /** Создаёт исключение с причиной недействительности токена. */
    public InvalidTokenException(String message) {
        super(message);
    }

    /** Создаёт исключение с причиной и исходным исключением. */
    public InvalidTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
