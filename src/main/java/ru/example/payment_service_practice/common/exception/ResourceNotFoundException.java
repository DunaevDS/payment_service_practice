package ru.example.payment_service_practice.common.exception;

/**
 * Исключение «ресурс не найден»: используется для отсутствующих платежей и пользователей.
 */
public class ResourceNotFoundException extends RuntimeException {

    /** Создаёт исключение с сообщением для клиента. */
    public ResourceNotFoundException(String message) {
        super(message);
    }
}
