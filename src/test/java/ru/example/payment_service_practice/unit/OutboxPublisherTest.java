package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.outbox.OutboxEvent;
import ru.example.payment_service_practice.outbox.OutboxEventRepository;
import ru.example.payment_service_practice.outbox.OutboxPublisher;
import ru.example.payment_service_practice.payment.PaymentMetrics;

/**
 * Unit-тесты OutboxPublisher: успешная отправка в Kafka, обработка ошибок и пустой батч.
 */
@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    private static final String TOPIC = "payment-events";
    private static final String EVENT_TYPE = "PAYMENT_CREATED";
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final int BATCH_SIZE = 5;

    @Mock
    private OutboxEventRepository repository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Mock
    private PaymentMetrics metrics;

    private OutboxPublisher publisher;
    private UUID aggregateId;
    private String payload;

    /** Настраивает свойства outbox, фиксированные часы и экземпляр публикатора. */
    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getOutbox().setTopic(TOPIC);
        properties.getOutbox().setBatchSize(BATCH_SIZE);
        properties.getOutbox().setSendTimeoutMs(1_000);
        publisher = new OutboxPublisher(repository, kafkaTemplate, properties, metrics,
                Clock.fixed(NOW, ZoneOffset.UTC));
        aggregateId = UUID.randomUUID();
        payload = "{\"paymentId\":\"" + aggregateId + "\"}";
    }

    /** Создаёт новое неопубликованное событие outbox для теста. */
    private OutboxEvent newEvent() {
        return new OutboxEvent(UUID.randomUUID(), "Payment", aggregateId, EVENT_TYPE, TOPIC, payload,
                NOW.minusSeconds(1));
    }

    /** Проверяет, что успешная отправка помечает событие опубликованным и фиксирует метрику. */
    @Test
    void publishesEventAndMarksItPublished() {
        OutboxEvent event = newEvent();
        CompletableFuture<SendResult<String, String>> future = CompletableFuture.completedFuture(null);
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of(event));
        when(kafkaTemplate.send(TOPIC, aggregateId.toString(), payload)).thenReturn(future);

        publisher.publishPending();

        verify(kafkaTemplate).send(TOPIC, aggregateId.toString(), payload);
        assertThat(event.getPublishedAt()).isEqualTo(NOW);
        assertThat(event.getAttempts()).isZero();
        assertThat(event.getLastError()).isNull();
        verify(metrics).recordOutboxPublished(EVENT_TYPE);
        verify(metrics, never()).recordOutboxFailure(anyString());
    }

    /** Проверяет, что при exceptionally завершённом future событие не публикуется и фиксируется ошибка. */
    @Test
    void registersFailureWhenKafkaFutureCompletesExceptionally() {
        OutboxEvent event = newEvent();
        CompletableFuture<SendResult<String, String>> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("kafka down"));
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of(event));
        when(kafkaTemplate.send(TOPIC, aggregateId.toString(), payload)).thenReturn(failedFuture);

        publisher.publishPending();

        assertThat(event.getPublishedAt()).isNull();
        assertThat(event.getAttempts()).isEqualTo(1);
        assertThat(event.getLastError()).isNotBlank().contains("kafka down");
        verify(metrics).recordOutboxFailure(EVENT_TYPE);
        verify(metrics, never()).recordOutboxPublished(anyString());
    }

    /** Проверяет, что при исключении из kafkaTemplate.send фиксируется ошибка и событие остаётся неопубликованным. */
    @Test
    void registersFailureWhenKafkaSendThrows() {
        OutboxEvent event = newEvent();
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of(event));
        when(kafkaTemplate.send(TOPIC, aggregateId.toString(), payload))
                .thenThrow(new RuntimeException("broker unavailable"));

        publisher.publishPending();

        assertThat(event.getPublishedAt()).isNull();
        assertThat(event.getAttempts()).isEqualTo(1);
        assertThat(event.getLastError()).isEqualTo("RuntimeException: broker unavailable");
        verify(metrics).recordOutboxFailure(EVENT_TYPE);
    }

    /** Проверяет, что при пустом списке событий Kafka не вызывается. */
    @Test
    void doesNotSendWhenNoPendingEvents() {
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of());

        publisher.publishPending();

        verify(repository).lockPending(BATCH_SIZE);
        verifyNoInteractions(kafkaTemplate, metrics);
    }

    /** Проверяет, что одиночная ошибка не блокирует остальные события батча: следующее событие публикуется. */
    @Test
    void continuesBatchAfterSingleFailureAndPublishesNextEvent() {
        OutboxEvent first = newEvent();
        OutboxEvent second = newEvent();
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of(first, second));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("boom")))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publishPending();

        verify(kafkaTemplate, times(2)).send(TOPIC, aggregateId.toString(), payload);
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(first.getPublishedAt()).isNull();
        assertThat(second.getAttempts()).isZero();
        assertThat(second.getPublishedAt()).isEqualTo(NOW);
        verify(metrics).recordOutboxFailure(EVENT_TYPE);
        verify(metrics).recordOutboxPublished(EVENT_TYPE);
    }

    /** Проверяет, что серия из трёх ошибок подряд (недоступная Kafka) прерывает обработку батча. */
    @Test
    void stopsBatchAfterThreeConsecutiveFailures() {
        OutboxEvent first = newEvent();
        OutboxEvent second = newEvent();
        OutboxEvent third = newEvent();
        OutboxEvent fourth = newEvent();
        when(repository.lockPending(BATCH_SIZE)).thenReturn(List.of(first, second, third, fourth));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("kafka down")));

        publisher.publishPending();

        verify(kafkaTemplate, times(3)).send(TOPIC, aggregateId.toString(), payload);
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(second.getAttempts()).isEqualTo(1);
        assertThat(third.getAttempts()).isEqualTo(1);
        assertThat(fourth.getAttempts()).isZero();
        assertThat(fourth.getPublishedAt()).isNull();
        verify(metrics, times(3)).recordOutboxFailure(EVENT_TYPE);
    }
}
