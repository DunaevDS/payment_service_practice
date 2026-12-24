package ru.example.payment_service_practice.common.exception;

/**
 * Исключение семантически некорректного запроса (валюта, сумма, формат и т.п.).
 */
public class InvalidRequestException extends RuntimeException {

    /** Создаёт исключение с описанием ошибки запроса. */
    public InvalidRequestException(String message) {
        super(message);
    }
}
