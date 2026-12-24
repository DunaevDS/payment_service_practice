package ru.example.payment_service_practice.common.exception;

/**
 * Исключение попытки зарегистрировать пользователя с уже занятым email.
 */
public class DuplicateEmailException extends RuntimeException {

    /** Создаёт исключение с сообщением о занятом email. */
    public DuplicateEmailException(String message) {
        super(message);
    }
}
