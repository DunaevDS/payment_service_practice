package ru.example.payment_service_practice.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Locale;

import ru.example.payment_service_practice.common.exception.InvalidRequestException;

/**
 * Нормализация денежных сумм: масштаб по валюте и банковское округление RoundingMode.HALF_EVEN.
 * Почему так: BigDecimal исключает двоичную погрешность double; HALF_EVEN — банковское округление без систематического смещения;
 * число знаков после запятой берётся из ISO 4217, чтобы USD/JPY/KWD обрабатывались корректно.
 */
public final class MoneyNormalizer {

    private static final int MAX_INTEGER_DIGITS = 15;

    /** Утилитарный класс: запрещает создание экземпляров. */
    private MoneyNormalizer() {
    }

    /**
     * Проверяет ISO-код валюты и возвращает его в верхнем регистре.
     *
     * @throws InvalidRequestException если валюта неизвестна или не поддерживается
     */
    public static String normalizeCurrency(String currency) {
        if (currency == null || currency.trim().length() != 3) {
            throw new InvalidRequestException("Код валюты должен состоять из трёх букв ISO 4217");
        }
        String code = currency.trim().toUpperCase(Locale.ROOT);
        try {
            Currency instance = Currency.getInstance(code);
            if (instance.getDefaultFractionDigits() < 0) {
                throw new InvalidRequestException("Валюта не поддерживает денежные операции: " + code);
            }
            return code;
        } catch (IllegalArgumentException ex) {
            throw new InvalidRequestException("Неизвестная валюта: " + code);
        }
    }

    /**
     * Приводит сумму к масштабу валюты с округлением HALF_EVEN и проверяет положительность и точность.
     *
     * @param amount исходная сумма
     * @param currency ISO-код валюты
     * @return сумма с масштабом валюты
     */
    public static BigDecimal normalizeAmount(BigDecimal amount, String currency) {
        if (amount == null) {
            throw new InvalidRequestException("Сумма обязательна");
        }
        String code = normalizeCurrency(currency);
        int scale = fractionDigits(code);
        BigDecimal normalized = amount.setScale(scale, RoundingMode.HALF_EVEN);
        if (normalized.signum() <= 0) {
            throw new InvalidRequestException("Сумма после округления должна быть больше нуля");
        }
        if (normalized.precision() - normalized.scale() > MAX_INTEGER_DIGITS) {
            throw new InvalidRequestException("Сумма превышает допустимую точность");
        }
        return normalized;
    }

    /** Возвращает количество знаков после запятой для валюты по ISO 4217. */
    public static int fractionDigits(String currency) {
        Currency instance = Currency.getInstance(currency);
        int digits = instance.getDefaultFractionDigits();
        if (digits < 0) {
            throw new InvalidRequestException("Валюта не поддерживает денежные операции: " + currency);
        }
        return digits;
    }
}
