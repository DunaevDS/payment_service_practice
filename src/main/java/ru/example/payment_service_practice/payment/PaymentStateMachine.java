package ru.example.payment_service_practice.payment;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import ru.example.payment_service_practice.common.exception.InvalidPaymentStateException;

/**
 * Явная state machine платежа: CREATED → AUTHORIZED → CAPTURED → SETTLED, а также возврат из CAPTURED/SETTLED в REFUNDED.
 * Почему так: правила переходов централизованы в одном месте, чтобы capture/refund не могли обойти этапы;
 * @Version на Payment дополнительно страхует от параллельных изменений одной сущности.
 */
public final class PaymentStateMachine {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED_TRANSITIONS = buildTransitions();

    /** Утилитарный класс: запрещает создание экземпляров. */
    private PaymentStateMachine() {
    }

    /**
     * Проверяет допустимость перехода между состояниями платежа.
     *
     * @param from текущее состояние
     * @param to целевое состояние
     * @return true, если переход разрешён
     */
    public static boolean canTransition(PaymentStatus from, PaymentStatus to) {
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * Проверяет переход и выбрасывает InvalidPaymentStateException при нарушении правил state machine.
     */
    public static void ensureAllowed(PaymentStatus from, PaymentStatus to) {
        if (!canTransition(from, to)) {
            throw new InvalidPaymentStateException(
                    "Недопустимый переход состояния платежа: " + from + " -> " + to);
        }
    }

    /** Строит таблицу разрешённых переходов состояний. */
    private static Map<PaymentStatus, Set<PaymentStatus>> buildTransitions() {
        Map<PaymentStatus, Set<PaymentStatus>> transitions = new EnumMap<>(PaymentStatus.class);
        transitions.put(PaymentStatus.CREATED, EnumSet.of(PaymentStatus.AUTHORIZED));
        transitions.put(PaymentStatus.AUTHORIZED, EnumSet.of(PaymentStatus.CAPTURED));
        transitions.put(PaymentStatus.CAPTURED, EnumSet.of(PaymentStatus.SETTLED, PaymentStatus.REFUNDED));
        transitions.put(PaymentStatus.SETTLED, EnumSet.of(PaymentStatus.REFUNDED));
        transitions.put(PaymentStatus.REFUNDED, EnumSet.noneOf(PaymentStatus.class));
        return transitions;
    }
}
