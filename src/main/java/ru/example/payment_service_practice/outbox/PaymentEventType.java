package ru.example.payment_service_practice.outbox;

/**
 * Типы доменных событий платежа, публикуемых через Transactional Outbox.
 */
public enum PaymentEventType {
    /** Платёж создан. */
    PAYMENT_CREATED,
    /** Платёж авторизован. */
    PAYMENT_AUTHORIZED,
    /** Платёж списан. */
    PAYMENT_CAPTURED,
    /** Платёж рассчитан. */
    PAYMENT_SETTLED,
    /** Платёж возвращён. */
    PAYMENT_REFUNDED
}
