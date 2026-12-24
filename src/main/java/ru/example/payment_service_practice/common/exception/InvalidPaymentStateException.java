package ru.example.payment_service_practice.common.exception;

/**
 * Исключение нарушения state machine платежа: переход состояния запрещён или статус не подходит для операции.
 */
public class InvalidPaymentStateException extends RuntimeException {

    /** Создаёт исключение с описанием запрещённого перехода. */
    public InvalidPaymentStateException(String message) {
        super(message);
    }
}
