package ru.example.payment_service_practice.payment;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Бизнес-метрики платежей, идемпотентности и outbox для Prometheus.
 * Почему так: Micrometer и Prometheus дают стандартный формат и теги для алертов; операции, replay и outbox
 * измеряются отдельно от стандартных JVM/HTTP/DataSource-метрик, чтобы деградацию было видно по конкретному этапу.
 */
@Component
public class PaymentMetrics {

    private static final String OPERATIONS = "payment.operations";
    private static final String OPERATION_DURATION = "payment.operation.duration";
    private static final String IDEMPOTENCY_REPLAYS = "payment.idempotency.replays";
    private static final String OUTBOX_PUBLISHED = "outbox.events.published";
    private static final String OUTBOX_FAILED = "outbox.events.failed";

    private final MeterRegistry registry;

    /** Создаёт компонент метрик поверх Micrometer MeterRegistry. */
    public PaymentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Запускает замер длительности операции платежа. */
    public Timer.Sample startTimer() {
        return Timer.start(registry);
    }

    /** Увеличивает счётчик операций и фиксирует длительность с тегами operation и result. */
    public void recordOperation(String operation, String result, Timer.Sample sample) {
        registry.counter(OPERATIONS, "operation", operation, "result", result).increment();
        if (sample != null) {
            sample.stop(Timer.builder(OPERATION_DURATION)
                    .tag("operation", operation)
                    .tag("result", result)
                    .register(registry));
        }
    }

    /** Увеличивает счётчик воспроизведённых идемпотентных ответов. */
    public void recordIdempotencyReplay(String operation) {
        registry.counter(IDEMPOTENCY_REPLAYS, "operation", operation).increment();
    }

    /** Увеличивает счётчик успешно опубликованных событий outbox. */
    public void recordOutboxPublished(String eventType) {
        registry.counter(OUTBOX_PUBLISHED, "event_type", eventType).increment();
    }

    /** Увеличивает счётчик неуспешных попыток публикации событий outbox. */
    public void recordOutboxFailure(String eventType) {
        registry.counter(OUTBOX_FAILED, "event_type", eventType).increment();
    }
}
