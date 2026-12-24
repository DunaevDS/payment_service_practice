package ru.example.payment_service_practice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import ru.example.payment_service_practice.integration.support.AbstractIntegrationTest;
import ru.example.payment_service_practice.integration.support.KafkaTestSupport;

/**
 * Сквозной e2e-тест: регистрация → JWT → создание платежа → authorize → capture → settlement → refund
 * с проверкой идемпотентности, Kafka-событий, outbox и метрик.
 */
class PaymentE2ETest extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** Проверяет полный жизненный цикл платежа через HTTP, Kafka, PostgreSQL и Redis. */
    @Test
    void fullPaymentLifecycleWithIdempotencyOutboxAndMetrics() throws Exception {
        String email = "e2e-" + UUID.randomUUID() + "@example.com";
        JsonNode tokens = registerUser(email, "Password123!");
        String accessToken = tokens.get("accessToken").asText();
        assertThat(tokens.get("tokenType").asText()).isEqualTo("Bearer");
        assertThat(tokens.get("expiresIn").asLong()).isEqualTo(900L);
        assertThat(tokens.get("refreshExpiresIn").asLong()).isEqualTo(604800L);

        ResponseEntity<String> me = getWithToken("/me", accessToken);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(me.getBody()).get("email").asText()).isEqualTo(email);

        UUID createKey = UUID.randomUUID();
        Map<String, Object> createBody = body("amount", new BigDecimal("10.015"), "currency", "usd",
                "description", "E2E payment");
        ResponseEntity<String> created = postJson("/payments", createBody, accessToken, createKey.toString());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode createdJson = objectMapper.readTree(created.getBody());
        UUID paymentId = UUID.fromString(createdJson.get("id").asText());
        assertThat(createdJson.get("status").asText()).isEqualTo("CREATED");
        assertThat(createdJson.get("currency").asText()).isEqualTo("USD");
        // 10.015 округляется HALF_EVEN до 10.02, так как предыдущая цифра 1 нечётная.
        assertThat(createdJson.get("amount").decimalValue()).isEqualByComparingTo("10.02");

        ResponseEntity<String> createReplay = postJson("/payments", createBody, accessToken, createKey.toString());
        assertThat(createReplay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode replayJson = objectMapper.readTree(createReplay.getBody());
        assertThat(UUID.fromString(replayJson.get("id").asText())).isEqualTo(paymentId);
        assertThat(replayJson.get("status").asText()).isEqualTo("CREATED");

        ResponseEntity<String> conflict = postJson("/payments",
                body("amount", new BigDecimal("99.99"), "currency", "USD"), accessToken, createKey.toString());
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(conflict.getBody()).get("code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");

        String authorizeKey = UUID.randomUUID().toString();
        ResponseEntity<String> authorized = postJson("/payments/" + paymentId + "/authorize", null, accessToken,
                authorizeKey);
        assertThat(authorized.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(authorized.getBody()).get("status").asText()).isEqualTo("AUTHORIZED");

        UUID captureKey = UUID.randomUUID();
        ResponseEntity<String> captured = postJson("/capture", body("paymentId", paymentId), accessToken,
                captureKey.toString());
        assertThat(captured.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode capturedJson = objectMapper.readTree(captured.getBody());
        assertThat(capturedJson.get("status").asText()).isEqualTo("CAPTURED");
        assertThat(capturedJson.get("capturedAt").isNull()).isFalse();

        ResponseEntity<String> captureReplay = postJson("/capture", body("paymentId", paymentId), accessToken,
                captureKey.toString());
        assertThat(captureReplay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(captureReplay.getBody()).get("status").asText()).isEqualTo("CAPTURED");

        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(250))
                .untilAsserted(() -> {
                    ResponseEntity<String> current = getWithToken("/payments/" + paymentId, accessToken);
                    assertThat(current.getStatusCode()).isEqualTo(HttpStatus.OK);
                    assertThat(objectMapper.readTree(current.getBody()).get("status").asText()).isEqualTo("SETTLED");
                });

        UUID refundKey = UUID.randomUUID();
        Map<String, Object> refundBody = body("paymentId", paymentId, "reason", "customer request");
        ResponseEntity<String> refunded = postJson("/refund", refundBody, accessToken, refundKey.toString());
        assertThat(refunded.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode refundedJson = objectMapper.readTree(refunded.getBody());
        assertThat(refundedJson.get("status").asText()).isEqualTo("REFUNDED");
        assertThat(refundedJson.get("refundedAt").isNull()).isFalse();

        ResponseEntity<String> refundReplay = postJson("/refund", refundBody, accessToken, refundKey.toString());
        assertThat(refundReplay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(refundReplay.getBody()).get("status").asText()).isEqualTo("REFUNDED");

        ResponseEntity<String> finalState = getWithToken("/payments/" + paymentId, accessToken);
        assertThat(finalState.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(finalState.getBody()).get("status").asText()).isEqualTo("REFUNDED");

        List<String> expectedEvents = List.of("PAYMENT_CREATED", "PAYMENT_AUTHORIZED", "PAYMENT_CAPTURED",
                "PAYMENT_SETTLED", "PAYMENT_REFUNDED");
        List<JsonNode> events = KafkaTestSupport.awaitPaymentEvents(KAFKA.getBootstrapServers(), paymentId,
                Set.copyOf(expectedEvents), Duration.ofSeconds(20));
        assertThat(events).extracting(node -> node.get("eventType").asText()).containsExactlyElementsOf(expectedEvents);
        assertThat(events).allSatisfy(node -> assertThat(node.get("paymentId").asText()).isEqualTo(paymentId.toString()));
        JsonNode refundEvent = events.get(events.size() - 1);
        assertThat(refundEvent.get("reason").asText()).isEqualTo("customer request");
        assertThat(refundEvent.get("status").asText()).isEqualTo("REFUNDED");
        assertThat(refundEvent.get("amount").decimalValue()).isEqualByComparingTo("10.02");

        Integer paymentCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payments WHERE id = ?",
                Integer.class, paymentId);
        assertThat(paymentCount).isEqualTo(1);
        Integer idempotencyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key IN (?, ?, ?)",
                Integer.class, createKey, UUID.fromString(authorizeKey), captureKey);
        assertThat(idempotencyCount).isEqualTo(3);

        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200))
                .untilAsserted(() -> {
                    Integer pending = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND published_at IS NULL",
                            Integer.class, paymentId);
                    assertThat(pending).isZero();
                });

        ResponseEntity<String> prometheus = getWithToken("/actuator/prometheus", null);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody())
                .contains("payment_operations_total")
                .contains("payment_idempotency_replays_total")
                .contains("payment_operation_duration_seconds")
                .contains("outbox_events_published_total")
                .contains("operation=\"create\"")
                .contains("result=\"replayed\"");

        ResponseEntity<String> health = getWithToken("/actuator/health", null);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(health.getBody()).get("status").asText()).isEqualTo("UP");
    }
}
