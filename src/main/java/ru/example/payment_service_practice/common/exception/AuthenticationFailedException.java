package ru.example.payment_service_practice.common.exception;

/**
 * Исключение неуспешной аутентификации: неверный email или пароль.
 */
public class AuthenticationFailedException extends RuntimeException {

    /** Создаёт исключение с безопасным сообщением без раскрытия причины. */
    public AuthenticationFailedException(String message) {
        super(message);
    }
}
