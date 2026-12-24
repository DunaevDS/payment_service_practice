package ru.example.payment_service_practice.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.payment.PaymentMetrics;

/**
 * Фоновый публикатор Transactional Outbox: отправляет неопубликованные события в Kafka и отмечает их published_at.
 * Гарантия доставки at-least-once: при сбое событие остаётся в outbox и будет повторено.
 * Почему так: polling outbox с FOR UPDATE SKIP LOCKED и порядком по seq не требует CDC (например, Debezium)
 * и сохраняет порядок событий платежа даже при нескольких экземплярах. Таймауты Kafka ограничивают удержание
 * транзакции, пул scheduler не даёт публикации блокировать settlement; одиночная ошибка не останавливает другие
 * платежи, а три ошибки подряд считаются недоступностью брокера.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int MAX_CONSECUTIVE_FAILURES = 3;

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final AppProperties properties;
    private final PaymentMetrics metrics;
    private final Clock clock;

    /** Создаёт публикатор outbox с репозиторием, KafkaTemplate, настройками, метриками и часами. */
    public OutboxPublisher(OutboxEventRepository repository, KafkaTemplate<String, String> kafkaTemplate,
            AppProperties properties, PaymentMetrics metrics, Clock clock) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Забирает батч неопубликованных событий с блокировкой SKIP LOCKED и отправляет их в Kafka.
     * Ключ сообщения — id платежа, что сохраняет порядок событий одного платежа в партиции.
     * При ошибке отправки событие остаётся неопубликованным, фиксируются попытка и текст ошибки.
     */
    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:500}")
    @Transactional
    public void publishPending() {
        List<OutboxEvent> events = repository.lockPending(properties.getOutbox().getBatchSize());
        if (events.isEmpty()) {
            return;
        }
        int consecutiveFailures = 0;
        for (OutboxEvent event : events) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getAggregateId().toString(), event.getPayload())
                        .get(properties.getOutbox().getSendTimeoutMs(), TimeUnit.MILLISECONDS);
                event.markPublished(Instant.now(clock));
                metrics.recordOutboxPublished(event.getEventType());
                consecutiveFailures = 0;
                log.info("Событие outbox опубликовано: eventId={}, eventType={}, paymentId={}",
                        event.getId(), event.getEventType(), event.getAggregateId());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                registerFailure(event, ex);
                break;
            } catch (Exception ex) {
                registerFailure(event, ex);
                consecutiveFailures++;
                // Одиночная ошибка (например, проблемное событие) не должна блокировать остальные платежи.
                // Серия ошибок подряд означает недоступность Kafka — прерываем батч до следующего опроса.
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    break;
                }
            }
        }
    }

    /** Фиксирует ошибку публикации события, обновляет метрику и пишет предупреждение в лог. */
    private void registerFailure(OutboxEvent event, Exception ex) {
        String error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
        event.registerFailure(error);
        metrics.recordOutboxFailure(event.getEventType());
        log.warn("Не удалось опубликовать событие outbox: eventId={}, eventType={}, attempt={}, error={}",
                event.getId(), event.getEventType(), event.getAttempts(), error);
    }
}
