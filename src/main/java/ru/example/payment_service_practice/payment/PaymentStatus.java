package ru.example.payment_service_practice.payment;

/**
 * Состояния платежа в state machine.
 */
public enum PaymentStatus {
    /** Платёж создан и ожидает авторизации. */
    CREATED,
    /** Платёж авторизован и ожидает capture. */
    AUTHORIZED,
    /** Средства списаны (capture выполнен). */
    CAPTURED,
    /** Платёж рассчитан с провайдером (settled). */
    SETTLED,
    /** Платёж полностью возвращён. */
    REFUNDED
}
