package ru.example.payment_service_practice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditLog;
import ru.example.payment_service_practice.audit.AuditLogRepository;
import ru.example.payment_service_practice.audit.AuditService;
import ru.example.payment_service_practice.integration.support.AbstractIntegrationTest;
import ru.example.payment_service_practice.integration.support.KafkaTestSupport;
import ru.example.payment_service_practice.outbox.OutboxEvent;
import ru.example.payment_service_practice.outbox.OutboxEventRepository;
import ru.example.payment_service_practice.outbox.OutboxService;
import ru.example.payment_service_practice.outbox.PaymentEventType;
import ru.example.payment_service_practice.payment.Payment;

/**
 * Интеграционные тесты Transactional Outbox и аудита с REQUIRES_NEW.
 */
class OutboxAndAuditIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private AuditService auditService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * Проверяет атомарность outbox: при откате бизнес-транзакции событие outbox исчезает,
     * а запись аудита в REQUIRES_NEW остаётся.
     */
    @Test
    void outboxRollsBackWithBusinessTransactionWhileAuditSurvives() {
        UUID userId = UUID.randomUUID();
        Payment payment = new Payment(new BigDecimal("5.00"), "USD", "rollback test", userId, Instant.now());
        UUID paymentId = payment.getId();

        transactionTemplate.executeWithoutResult(status -> {
            outboxService.append(payment, PaymentEventType.PAYMENT_CREATED, null, Instant.now());
            auditService.log(userId, AuditAction.PAYMENT_CREATED, "PAYMENT", paymentId.toString(),
                    Map.of("scenario", "rollback"));
            status.setRollbackOnly();
        });

        assertThat(outboxEventRepository.findByAggregateIdOrderByCreatedAtAsc(paymentId)).isEmpty();
        List<AuditLog> logs = auditLogRepository.findByActionOrderByCreatedAtAsc(AuditAction.PAYMENT_CREATED.name());
        assertThat(logs).anySatisfy(entry -> {
            assertThat(entry.getUserId()).isEqualTo(userId);
            assertThat(entry.getEntityId()).isEqualTo(paymentId.toString());
            assertThat(entry.getDetails()).contains("rollback");
        });
    }

    /**
     * Проверяет, что lockPending выдаёт только головное событие платежа и не даёт обогнать его следующему событию
     * того же агрегата (порядок событий сохраняется даже при нескольких экземплярах publisher).
     */
    @Test
    @Transactional
    void locksOnlyHeadEventPerPaymentUntilItIsPublished() {
        Payment payment = new Payment(new BigDecimal("7.00"), "USD", "ordering", UUID.randomUUID(), Instant.now());
        Instant now = Instant.now();
        outboxService.append(payment, PaymentEventType.PAYMENT_CREATED, null, now);
        outboxService.append(payment, PaymentEventType.PAYMENT_AUTHORIZED, null, now.plusSeconds(1));
        outboxEventRepository.flush();

        List<OutboxEvent> locked = outboxEventRepository.lockPending(1000);
        List<OutboxEvent> forPayment = locked.stream()
                .filter(event -> event.getAggregateId().equals(payment.getId()))
                .toList();

        assertThat(forPayment).hasSize(1);
        assertThat(forPayment.get(0).getEventType()).isEqualTo("PAYMENT_CREATED");
    }

    /** Проверяет, что событие из outbox доставляется в Kafka, помечается опубликованным и видно в метриках Prometheus. */
    @Test
    void outboxEventIsPublishedToKafkaAndExposedInMetrics() throws Exception {
        String email = "outbox-" + UUID.randomUUID() + "@example.com";
        String accessToken = registerUser(email, "Password123!").get("accessToken").asText();
        ResponseEntity<String> created = postJson("/payments",
                body("amount", new BigDecimal("15.50"), "currency", "USD", "description", "outbox"),
                accessToken, UUID.randomUUID().toString());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID paymentId = UUID.fromString(objectMapper.readTree(created.getBody()).get("id").asText());

        List<JsonNode> events = KafkaTestSupport.awaitPaymentEvents(KAFKA.getBootstrapServers(), paymentId,
                Set.of("PAYMENT_CREATED"), Duration.ofSeconds(20));
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(event.get("eventType").asText()).isEqualTo("PAYMENT_CREATED");
        assertThat(event.get("paymentId").asText()).isEqualTo(paymentId.toString());
        assertThat(event.get("amount").decimalValue()).isEqualByComparingTo("15.50");
        assertThat(event.get("occurredAt").asText()).isNotBlank();

        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200))
                .untilAsserted(() -> {
                    Integer pending = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND published_at IS NULL",
                            Integer.class, paymentId);
                    assertThat(pending).isZero();
                });
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT event_type, topic, attempts, payload FROM outbox_events WHERE aggregate_id = ?", paymentId);
        assertThat(row.get("event_type")).isEqualTo("PAYMENT_CREATED");
        assertThat(row.get("topic")).isEqualTo(KAFKA_TOPIC);
        assertThat(((Number) row.get("attempts")).intValue()).isZero();
        assertThat(row.get("payload").toString()).contains(paymentId.toString());

        ResponseEntity<String> prometheus = getWithToken("/actuator/prometheus", null);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody())
                .contains("outbox_events_published_total")
                .contains("payment_operations_total")
                .contains("event_type=\"PAYMENT_CREATED\"");
    }
}
