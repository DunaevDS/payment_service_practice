package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import ru.example.payment_service_practice.common.exception.InvalidRequestException;
import ru.example.payment_service_practice.payment.MoneyNormalizer;

/**
 * Unit-тесты MoneyNormalizer: банковское округление HALF_EVEN, масштаб валют и валидация сумм.
 */
class MoneyNormalizerTest {

    /** Проверяет, что 1.005 USD округляется HALF_EVEN вниз до 1.00. */
    @Test
    void roundsHalfEvenDownWhenEvenDigitPrecedesFive() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("1.005"), "USD");
        assertThat(result).isEqualTo(new BigDecimal("1.00"));
    }

    /** Проверяет, что 1.015 USD округляется HALF_EVEN вверх до 1.02. */
    @Test
    void roundsHalfEvenUpWhenOddDigitPrecedesFive() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("1.015"), "USD");
        assertThat(result).isEqualTo(new BigDecimal("1.02"));
    }

    /** Проверяет, что 1.025 USD округляется HALF_EVEN вниз до 1.02. */
    @Test
    void roundsHalfEvenToEvenDigitFor1Point025() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("1.025"), "USD");
        assertThat(result).isEqualTo(new BigDecimal("1.02"));
    }

    /** Проверяет банковское округление для валюты без дробной части: 2.5 JPY -> 2. */
    @Test
    void roundsHalfToEvenDownForJpy() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("2.5"), "JPY");
        assertThat(result).isEqualTo(new BigDecimal("2"));
    }

    /** Проверяет банковское округление для валюты без дробной части: 3.5 JPY -> 4. */
    @Test
    void roundsHalfToEvenUpForJpy() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("3.5"), "JPY");
        assertThat(result).isEqualTo(new BigDecimal("4"));
    }

    /** Проверяет, что валюта KWD приводится к масштабу 3 с округлением HALF_EVEN. */
    @Test
    void normalizesKwdToThreeFractionDigits() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("1.2345"), "KWD");
        assertThat(result).isEqualTo(new BigDecimal("1.234"));
    }

    /** Проверяет количество знаков после запятой для USD, JPY и KWD. */
    @Test
    void returnsFractionDigitsForSupportedCurrencies() {
        assertThat(MoneyNormalizer.fractionDigits("USD")).isEqualTo(2);
        assertThat(MoneyNormalizer.fractionDigits("JPY")).isEqualTo(0);
        assertThat(MoneyNormalizer.fractionDigits("KWD")).isEqualTo(3);
    }

    /** Проверяет, что normalizeCurrency обрезает пробелы и приводит код валюты к верхнему регистру. */
    @Test
    void normalizesCurrencyCodeToUpperCase() {
        assertThat(MoneyNormalizer.normalizeCurrency(" usd ")).isEqualTo("USD");
    }

    /** Проверяет отклонение неизвестной валюты. */
    @Test
    void rejectsUnknownCurrency() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(new BigDecimal("10.00"), "ZZZ"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("ZZZ");
    }

    /** Проверяет отклонение null-валюты, пустой строки и кода неверной длины. */
    @Test
    void rejectsNullOrMalformedCurrency() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeCurrency(null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> MoneyNormalizer.normalizeCurrency("US"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> MoneyNormalizer.normalizeCurrency("   "))
                .isInstanceOf(InvalidRequestException.class);
    }

    /** Проверяет отклонение null-суммы. */
    @Test
    void rejectsNullAmount() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(null, "USD"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("обязательна");
    }

    /** Проверяет отклонение суммы, которая после округления превращается в ноль. */
    @Test
    void rejectsAmountThatRoundsToZero() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(new BigDecimal("0.004"), "USD"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("больше нуля");
        // 0.005 при HALF_EVEN округляется к чётному нулю
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(new BigDecimal("0.005"), "USD"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("больше нуля");
    }

    /** Проверяет отклонение отрицательной суммы. */
    @Test
    void rejectsNegativeAmount() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(new BigDecimal("-1.00"), "USD"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("больше нуля");
    }

    /** Проверяет отклонение суммы, превышающей допустимую точность (больше 15 цифр целой части). */
    @Test
    void rejectsAmountExceedingIntegerPrecision() {
        assertThatThrownBy(() -> MoneyNormalizer.normalizeAmount(new BigDecimal("1000000000000000.00"), "USD"))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("точность");
    }

    /** Проверяет, что сумма ровно с 15 цифрами целой части принимается. */
    @Test
    void acceptsAmountWithMaxIntegerDigits() {
        BigDecimal result = MoneyNormalizer.normalizeAmount(new BigDecimal("999999999999999.99"), "USD");
        assertThat(result).isEqualTo(new BigDecimal("999999999999999.99"));
    }
}
