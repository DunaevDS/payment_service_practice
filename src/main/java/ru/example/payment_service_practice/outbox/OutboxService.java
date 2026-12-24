package ru.example.payment_service_practice.outbox;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.payment.MoneyNormalizer;
import ru.example.payment_service_practice.payment.Payment;

/**
 * Сервис добавления событий платежа в Transactional Outbox в рамках транзакции бизнес-операции.
 * Почему так: запись события в ту же транзакцию, что и изменение платежа, устраняет рассинхрон PostgreSQL и Kafka;
 * Propagation.MANDATORY запрещает писать в outbox вне транзакции и делает откат платежа и события единым.
 */
@Service
public class OutboxService {

    private static final String AGGREGATE_TYPE = "PAYMENT";

    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    /** Создаёт сервис outbox с репозиторием, сериализатором и настройками топика. */
    public OutboxService(OutboxEventRepository repository, ObjectMapper objectMapper, AppProperties properties) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * Создаёт событие платежа и сохраняет его в outbox в текущей (обязательной) транзакции.
     * Откат транзакции платежа автоматически откатывает и событие, обеспечивая атомарность.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent append(Payment payment, PaymentEventType eventType, String reason, Instant now) {
        UUID eventId = UUID.randomUUID();
        BigDecimal normalizedAmount = MoneyNormalizer.normalizeAmount(payment.getAmount(), payment.getCurrency());
        PaymentEvent event = new PaymentEvent(
                eventId,
                eventType.name(),
                payment.getId(),
                payment.getCreatedBy(),
                payment.getStatus().name(),
                normalizedAmount,
                payment.getCurrency(),
                payment.getDescription(),
                reason,
                now);
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось сериализовать событие " + eventType, ex);
        }
        OutboxEvent outboxEvent = new OutboxEvent(eventId, AGGREGATE_TYPE, payment.getId(), eventType.name(),
                properties.getOutbox().getTopic(), payload, now);
        return repository.save(outboxEvent);
    }
}
