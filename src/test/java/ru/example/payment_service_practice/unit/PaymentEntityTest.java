package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import ru.example.payment_service_practice.common.exception.InvalidPaymentStateException;
import ru.example.payment_service_practice.payment.Payment;
import ru.example.payment_service_practice.payment.PaymentStatus;

/**
 * Unit-тесты сущности Payment: начальное состояние, переходы и временные отметки этапов.
 */
class PaymentEntityTest {

    /** Проверяет, что конструктор создаёт платёж в статусе CREATED с createdAt и updatedAt. */
    @Test
    void constructorCreatesPaymentInCreatedStatus() {
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        UUID createdBy = UUID.randomUUID();

        Payment payment = new Payment(new BigDecimal("10.00"), "USD", "Тестовый платёж", createdBy, now);

        assertThat(payment.getId()).isNotNull();
        assertThat(payment.getAmount()).isEqualByComparingTo("10.00");
        assertThat(payment.getCurrency()).isEqualTo("USD");
        assertThat(payment.getDescription()).isEqualTo("Тестовый платёж");
        assertThat(payment.getCreatedBy()).isEqualTo(createdBy);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(payment.getCreatedAt()).isEqualTo(now);
        assertThat(payment.getUpdatedAt()).isEqualTo(now);
        assertThat(payment.getAuthorizedAt()).isNull();
        assertThat(payment.getCapturedAt()).isNull();
        assertThat(payment.getSettledAt()).isNull();
        assertThat(payment.getRefundedAt()).isNull();
    }

    /** Проверяет, что переходы по цепочке проставляют timestamp этапов и обновляют статус и updatedAt. */
    @Test
    void transitionsSetStageTimestampsAndUpdateStatus() {
        Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
        Instant authorizedAt = Instant.parse("2026-01-01T10:01:00Z");
        Instant capturedAt = Instant.parse("2026-01-01T10:02:00Z");
        Instant settledAt = Instant.parse("2026-01-01T10:03:00Z");
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", null, UUID.randomUUID(), createdAt);

        payment.transitionTo(PaymentStatus.AUTHORIZED, authorizedAt);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(payment.getAuthorizedAt()).isEqualTo(authorizedAt);
        assertThat(payment.getUpdatedAt()).isEqualTo(authorizedAt);
        assertThat(payment.getCapturedAt()).isNull();

        payment.transitionTo(PaymentStatus.CAPTURED, capturedAt);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(payment.getCapturedAt()).isEqualTo(capturedAt);
        assertThat(payment.getUpdatedAt()).isEqualTo(capturedAt);
        assertThat(payment.getAuthorizedAt()).isEqualTo(authorizedAt);

        payment.transitionTo(PaymentStatus.SETTLED, settledAt);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SETTLED);
        assertThat(payment.getSettledAt()).isEqualTo(settledAt);
        assertThat(payment.getUpdatedAt()).isEqualTo(settledAt);
        assertThat(payment.getCreatedAt()).isEqualTo(createdAt);
        assertThat(payment.getRefundedAt()).isNull();
    }

    /** Проверяет, что возврат из CAPTURED проставляет refundedAt и статус REFUNDED. */
    @Test
    void refundFromCapturedSetsRefundedAt() {
        Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
        Instant captureTime = Instant.parse("2026-01-01T10:01:00Z");
        Instant refundTime = Instant.parse("2026-01-01T10:02:00Z");
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", null, UUID.randomUUID(), createdAt);
        payment.transitionTo(PaymentStatus.AUTHORIZED, createdAt.plusSeconds(1));
        payment.transitionTo(PaymentStatus.CAPTURED, captureTime);

        payment.transitionTo(PaymentStatus.REFUNDED, refundTime);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundedAt()).isEqualTo(refundTime);
        assertThat(payment.getUpdatedAt()).isEqualTo(refundTime);
        assertThat(payment.getSettledAt()).isNull();
    }

    /** Проверяет, что возврат из SETTLED проставляет refundedAt и статус REFUNDED. */
    @Test
    void refundFromSettledSetsRefundedAt() {
        Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
        Instant refundTime = Instant.parse("2026-01-01T10:05:00Z");
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", null, UUID.randomUUID(), createdAt);
        payment.transitionTo(PaymentStatus.AUTHORIZED, createdAt.plusSeconds(1));
        payment.transitionTo(PaymentStatus.CAPTURED, createdAt.plusSeconds(2));
        payment.transitionTo(PaymentStatus.SETTLED, createdAt.plusSeconds(3));

        payment.transitionTo(PaymentStatus.REFUNDED, refundTime);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundedAt()).isEqualTo(refundTime);
        assertThat(payment.getUpdatedAt()).isEqualTo(refundTime);
    }

    /** Проверяет, что запрещённый переход бросает исключение и не меняет статус и updatedAt. */
    @Test
    void forbiddenTransitionThrowsAndKeepsState() {
        Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", null, UUID.randomUUID(), createdAt);

        assertThatThrownBy(() -> payment.transitionTo(PaymentStatus.CAPTURED, createdAt.plusSeconds(1)))
                .isInstanceOf(InvalidPaymentStateException.class);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(payment.getUpdatedAt()).isEqualTo(createdAt);
        assertThat(payment.getCapturedAt()).isNull();
    }

    /** Проверяет, что из REFUNDED любой следующий переход запрещён. */
    @Test
    void anyTransitionFromRefundedThrows() {
        Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", null, UUID.randomUUID(), createdAt);
        payment.transitionTo(PaymentStatus.AUTHORIZED, createdAt.plusSeconds(1));
        payment.transitionTo(PaymentStatus.CAPTURED, createdAt.plusSeconds(2));
        Instant refundedAt = createdAt.plusSeconds(3);
        payment.transitionTo(PaymentStatus.REFUNDED, refundedAt);

        for (PaymentStatus target : PaymentStatus.values()) {
            assertThatThrownBy(() -> payment.transitionTo(target, createdAt.plusSeconds(10)))
                    .as("переход REFUNDED -> %s", target)
                    .isInstanceOf(InvalidPaymentStateException.class);
        }
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getUpdatedAt()).isEqualTo(refundedAt);
    }
}
