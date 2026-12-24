package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import ru.example.payment_service_practice.common.exception.InvalidPaymentStateException;
import ru.example.payment_service_practice.payment.PaymentStateMachine;
import ru.example.payment_service_practice.payment.PaymentStatus;

/**
 * Unit-тесты PaymentStateMachine: разрешённые и запрещённые переходы состояний платежа.
 */
class PaymentStateMachineTest {

    /** Проверяет всю разрешённую цепочку CREATED -> AUTHORIZED -> CAPTURED -> SETTLED и возвраты в REFUNDED. */
    @Test
    void allowsAllValidTransitions() {
        PaymentStatus[][] allowed = {
                {PaymentStatus.CREATED, PaymentStatus.AUTHORIZED},
                {PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED},
                {PaymentStatus.CAPTURED, PaymentStatus.SETTLED},
                {PaymentStatus.CAPTURED, PaymentStatus.REFUNDED},
                {PaymentStatus.SETTLED, PaymentStatus.REFUNDED}
        };
        for (PaymentStatus[] pair : allowed) {
            assertThat(PaymentStateMachine.canTransition(pair[0], pair[1]))
                    .as("переход %s -> %s должен быть разрешён", pair[0], pair[1])
                    .isTrue();
            assertThatCode(() -> PaymentStateMachine.ensureAllowed(pair[0], pair[1]))
                    .doesNotThrowAnyException();
        }
    }

    /** Проверяет, что ensureAllowed не бросает исключение для разрешённого перехода. */
    @Test
    void ensureAllowedDoesNotThrowForAllowedTransition() {
        assertThatCode(() -> PaymentStateMachine.ensureAllowed(PaymentStatus.CREATED, PaymentStatus.AUTHORIZED))
                .doesNotThrowAnyException();
    }

    /** Проверяет, что переходы мимо цепочки (CREATED->CAPTURED, AUTHORIZED->SETTLED и др.) запрещены. */
    @Test
    void rejectsSkippedStageTransitions() {
        PaymentStatus[][] forbidden = {
                {PaymentStatus.CREATED, PaymentStatus.CAPTURED},
                {PaymentStatus.CREATED, PaymentStatus.SETTLED},
                {PaymentStatus.CREATED, PaymentStatus.REFUNDED},
                {PaymentStatus.CREATED, PaymentStatus.CREATED},
                {PaymentStatus.AUTHORIZED, PaymentStatus.SETTLED},
                {PaymentStatus.AUTHORIZED, PaymentStatus.REFUNDED},
                {PaymentStatus.AUTHORIZED, PaymentStatus.CREATED},
                {PaymentStatus.CAPTURED, PaymentStatus.AUTHORIZED},
                {PaymentStatus.CAPTURED, PaymentStatus.CREATED},
                {PaymentStatus.CAPTURED, PaymentStatus.CAPTURED},
                {PaymentStatus.SETTLED, PaymentStatus.CAPTURED},
                {PaymentStatus.SETTLED, PaymentStatus.CREATED},
                {PaymentStatus.SETTLED, PaymentStatus.SETTLED}
        };
        for (PaymentStatus[] pair : forbidden) {
            assertThat(PaymentStateMachine.canTransition(pair[0], pair[1]))
                    .as("переход %s -> %s должен быть запрещён", pair[0], pair[1])
                    .isFalse();
            assertThatThrownBy(() -> PaymentStateMachine.ensureAllowed(pair[0], pair[1]))
                    .as("ensureAllowed(%s, %s)", pair[0], pair[1])
                    .isInstanceOf(InvalidPaymentStateException.class)
                    .hasMessageContaining(pair[0].name())
                    .hasMessageContaining(pair[1].name());
        }
    }

    /** Проверяет, что из терминального состояния REFUNDED запрещён любой переход. */
    @Test
    void rejectsAnyTransitionFromRefunded() {
        for (PaymentStatus target : PaymentStatus.values()) {
            assertThat(PaymentStateMachine.canTransition(PaymentStatus.REFUNDED, target))
                    .as("переход REFUNDED -> %s", target)
                    .isFalse();
            assertThatThrownBy(() -> PaymentStateMachine.ensureAllowed(PaymentStatus.REFUNDED, target))
                    .isInstanceOf(InvalidPaymentStateException.class);
        }
    }

    /** Проверяет полную матрицу переходов: запрещены все пары вне списка разрешённых. */
    @Test
    void forbidsAllTransitionsOutsideAllowedMatrix() {
        PaymentStatus[][] allowed = {
                {PaymentStatus.CREATED, PaymentStatus.AUTHORIZED},
                {PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED},
                {PaymentStatus.CAPTURED, PaymentStatus.SETTLED},
                {PaymentStatus.CAPTURED, PaymentStatus.REFUNDED},
                {PaymentStatus.SETTLED, PaymentStatus.REFUNDED}
        };
        for (PaymentStatus from : PaymentStatus.values()) {
            for (PaymentStatus to : PaymentStatus.values()) {
                boolean isAllowed = false;
                for (PaymentStatus[] pair : allowed) {
                    if (pair[0] == from && pair[1] == to) {
                        isAllowed = true;
                        break;
                    }
                }
                if (isAllowed) {
                    assertThatCode(() -> PaymentStateMachine.ensureAllowed(from, to))
                            .as("разрешённый переход %s -> %s", from, to)
                            .doesNotThrowAnyException();
                } else {
                    assertThatThrownBy(() -> PaymentStateMachine.ensureAllowed(from, to))
                            .as("запрещённый переход %s -> %s", from, to)
                            .isInstanceOf(InvalidPaymentStateException.class);
                }
            }
        }
    }
}
