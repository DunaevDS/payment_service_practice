package ru.example.payment_service_practice.audit;

/**
 * Перечень действий, фиксируемых в аудит-логе.
 */
public enum AuditAction {
    /** Регистрация пользователя. */
    REGISTER,
    /** Неуспешная попытка регистрации. */
    REGISTER_FAILED,
    /** Успешный вход. */
    LOGIN_SUCCESS,
    /** Неуспешная попытка входа. */
    LOGIN_FAILED,
    /** Обновление пары токенов. */
    TOKEN_REFRESHED,
    /** Неуспешная попытка обновления токена. */
    TOKEN_REFRESH_FAILED,
    /** Выход пользователя. */
    LOGOUT,
    /** Создание платежа. */
    PAYMENT_CREATED,
    /** Авторизация платежа. */
    PAYMENT_AUTHORIZED,
    /** Списание платежа. */
    PAYMENT_CAPTURED,
    /** Settlement платежа. */
    PAYMENT_SETTLED,
    /** Возврат платежа. */
    PAYMENT_REFUNDED
}
