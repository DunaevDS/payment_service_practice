package ru.example.payment_service_practice.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import ru.example.payment_service_practice.integration.support.AbstractIntegrationTest;

/**
 * Интеграционные тесты идемпотентности, гонок Idempotency-Key, state machine и контроля владельца платежа.
 */
class PaymentIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** Проверяет, что два одновременных запроса с одним Idempotency-Key создают один платёж и один возвращают одинаковый ответ. */
    @Test
    void concurrentRequestsWithSameKeyCreateSinglePayment() throws Exception {
        String email = "race-" + UUID.randomUUID() + "@example.com";
        String accessToken = registerUser(email, "Password123!").get("accessToken").asText();
        UUID userId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
        UUID key = UUID.randomUUID();
        Map<String, Object> requestBody = body("amount", new BigDecimal("25.00"), "currency", "USD",
                "description", "concurrent");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<String>>> futures = List.of(
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/payments", requestBody, accessToken, key.toString());
                    }),
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/payments", requestBody, accessToken, key.toString());
                    }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            ResponseEntity<String> first = futures.get(0).get(20, TimeUnit.SECONDS);
            ResponseEntity<String> second = futures.get(1).get(20, TimeUnit.SECONDS);
            assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            JsonNode firstJson = objectMapper.readTree(first.getBody());
            JsonNode secondJson = objectMapper.readTree(second.getBody());
            assertThat(firstJson.get("id").asText()).isEqualTo(secondJson.get("id").asText());
            assertThat(firstJson.get("status").asText()).isEqualTo("CREATED");
            assertThat(secondJson.get("status").asText()).isEqualTo("CREATED");

            Integer paymentsCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payments WHERE created_by = ?", Integer.class, userId);
            Integer keysCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key = ?", Integer.class, key);
            UUID paymentId = UUID.fromString(firstJson.get("id").asText());
            Integer createdEvents = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'PAYMENT_CREATED'",
                    Integer.class, paymentId);
            assertThat(paymentsCount).isEqualTo(1);
            assertThat(keysCount).isEqualTo(1);
            assertThat(createdEvents).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    /** Проверяет воспроизведение сохранённого снимка ответа и конфликты при другом теле, операции или пользователе. */
    @Test
    void replayReturnsStoredSnapshotAndConflictsOnMismatch() throws Exception {
        String email = "snapshot-" + UUID.randomUUID() + "@example.com";
        String accessToken = registerUser(email, "Password123!").get("accessToken").asText();
        UUID createKey = UUID.randomUUID();
        Map<String, Object> createBody = body("amount", new BigDecimal("50.00"), "currency", "USD");

        ResponseEntity<String> created = postJson("/payments", createBody, accessToken, createKey.toString());
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID paymentId = UUID.fromString(objectMapper.readTree(created.getBody()).get("id").asText());

        ResponseEntity<String> authorized = postJson("/payments/" + paymentId + "/authorize", null, accessToken,
                UUID.randomUUID().toString());
        assertThat(authorized.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> replay = postJson("/payments", createBody, accessToken, createKey.toString());
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode replayJson = objectMapper.readTree(replay.getBody());
        assertThat(replayJson.get("id").asText()).isEqualTo(paymentId.toString());
        // Снимок ответа сохранён на момент создания, поэтому статус остаётся CREATED, хотя платёж уже AUTHORIZED.
        assertThat(replayJson.get("status").asText()).isEqualTo("CREATED");

        ResponseEntity<String> differentBody = postJson("/payments",
                body("amount", new BigDecimal("51.00"), "currency", "USD"), accessToken, createKey.toString());
        assertThat(differentBody.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(differentBody.getBody()).get("code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");

        ResponseEntity<String> differentOperation = postJson("/payments/" + paymentId + "/capture", null,
                accessToken, createKey.toString());
        assertThat(differentOperation.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(differentOperation.getBody()).get("code").asText())
                .isEqualTo("IDEMPOTENCY_CONFLICT");

        String otherEmail = "other-" + UUID.randomUUID() + "@example.com";
        String otherToken = registerUser(otherEmail, "Password123!").get("accessToken").asText();
        ResponseEntity<String> otherUser = postJson("/payments", createBody, otherToken, createKey.toString());
        assertThat(otherUser.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(otherUser.getBody()).get("code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
    }

    /** Проверяет запрет недопустимых переходов, откат idempotency/outbox при ошибке и изоляцию чужих платежей. */
    @Test
    void invalidTransitionsRollbackAndOwnershipProtection() throws Exception {
        String email = "state-" + UUID.randomUUID() + "@example.com";
        String accessToken = registerUser(email, "Password123!").get("accessToken").asText();
        String otherToken = registerUser("stranger-" + UUID.randomUUID() + "@example.com", "Password123!")
                .get("accessToken").asText();

        ResponseEntity<String> created = postJson("/payments",
                body("amount", new BigDecimal("10.00"), "currency", "USD"), accessToken, UUID.randomUUID().toString());
        UUID paymentId = UUID.fromString(objectMapper.readTree(created.getBody()).get("id").asText());

        UUID failedCaptureKey = UUID.randomUUID();
        ResponseEntity<String> invalidCapture = postJson("/payments/" + paymentId + "/capture", null, accessToken,
                failedCaptureKey.toString());
        assertThat(invalidCapture.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(invalidCapture.getBody()).get("code").asText())
                .isEqualTo("INVALID_PAYMENT_STATE");

        UUID failedRefundKey = UUID.randomUUID();
        ResponseEntity<String> invalidRefund = postJson("/refund",
                body("paymentId", paymentId, "reason", "too early"), accessToken, failedRefundKey.toString());
        assertThat(invalidRefund.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(invalidRefund.getBody()).get("code").asText())
                .isEqualTo("INVALID_PAYMENT_STATE");

        Integer rolledBackKeys = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key IN (?, ?)", Integer.class,
                failedCaptureKey, failedRefundKey);
        Integer outboxAfterFailures = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?", Integer.class, paymentId);
        assertThat(rolledBackKeys).isZero();
        assertThat(outboxAfterFailures).isEqualTo(1);

        assertThat(getWithToken("/payments/" + paymentId, otherToken).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<String> foreignAuthorize = postJson("/payments/" + paymentId + "/authorize", null, otherToken,
                UUID.randomUUID().toString());
        assertThat(foreignAuthorize.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<String> foreignCapture = postJson("/capture", body("paymentId", paymentId), otherToken,
                UUID.randomUUID().toString());
        assertThat(foreignCapture.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(postJson("/payments/" + paymentId + "/authorize", null, accessToken, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(postJson("/payments/" + paymentId + "/capture", null, accessToken, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        UUID firstRefundKey = UUID.randomUUID();
        ResponseEntity<String> refunded = postJson("/payments/" + paymentId + "/refund",
                body("reason", "full refund"), accessToken, firstRefundKey.toString());
        assertThat(refunded.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(refunded.getBody()).get("status").asText()).isEqualTo("REFUNDED");

        ResponseEntity<String> secondRefund = postJson("/payments/" + paymentId + "/refund", body("reason", "again"),
                accessToken, UUID.randomUUID().toString());
        assertThat(secondRefund.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(secondRefund.getBody()).get("code").asText())
                .isEqualTo("INVALID_PAYMENT_STATE");
    }

    /**
     * Проверяет, что две параллельные мутации одного платежа с разными ключами сериализуются блокировкой строки:
     * один refund успешен, второй получает 409 INVALID_PAYMENT_STATE (а не 500), событие PAYMENT_REFUNDED ровно одно.
     */
    @Test
    void concurrentRefundsWithDifferentKeysAreSerialized() throws Exception {
        String accessToken = registerUser("refund-race-" + UUID.randomUUID() + "@example.com", "Password123!")
                .get("accessToken").asText();
        ResponseEntity<String> created = postJson("/payments",
                body("amount", new BigDecimal("30.00"), "currency", "USD"), accessToken, UUID.randomUUID().toString());
        UUID paymentId = UUID.fromString(objectMapper.readTree(created.getBody()).get("id").asText());
        assertThat(postJson("/payments/" + paymentId + "/authorize", null, accessToken, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(postJson("/payments/" + paymentId + "/capture", null, accessToken, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<String>>> futures = List.of(
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/payments/" + paymentId + "/refund", body("reason", "first"),
                                accessToken, UUID.randomUUID().toString());
                    }),
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/payments/" + paymentId + "/refund", body("reason", "second"),
                                accessToken, UUID.randomUUID().toString());
                    }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            ResponseEntity<String> first = futures.get(0).get(20, TimeUnit.SECONDS);
            ResponseEntity<String> second = futures.get(1).get(20, TimeUnit.SECONDS);
            List<Integer> statuses = List.of(first.getStatusCode().value(), second.getStatusCode().value());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);

            ResponseEntity<String> loser = first.getStatusCode().value() == 200 ? second : first;
            assertThat(objectMapper.readTree(loser.getBody()).get("code").asText())
                    .isEqualTo("INVALID_PAYMENT_STATE");

            Integer refundedEvents = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'PAYMENT_REFUNDED'",
                    Integer.class, paymentId);
            assertThat(refundedEvents).isEqualTo(1);
            ResponseEntity<String> current = getWithToken("/payments/" + paymentId, accessToken);
            assertThat(objectMapper.readTree(current.getBody()).get("status").asText()).isEqualTo("REFUNDED");
        } finally {
            executor.shutdownNow();
        }
    }

    /** Проверяет path-эндпоинты capture/refund и валидацию заголовка Idempotency-Key и тела запроса. */
    @Test
    void pathEndpointsAndRequestValidation() throws Exception {
        String accessToken = registerUser("path-" + UUID.randomUUID() + "@example.com", "Password123!")
                .get("accessToken").asText();

        ResponseEntity<String> missingHeader = postJson("/payments",
                body("amount", new BigDecimal("1.00"), "currency", "USD"), accessToken, null);
        assertThat(missingHeader.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(missingHeader.getBody()).get("code").asText()).isEqualTo("MISSING_HEADER");

        ResponseEntity<String> malformedHeader = postJson("/payments",
                body("amount", new BigDecimal("1.00"), "currency", "USD"), accessToken, "not-a-uuid");
        assertThat(malformedHeader.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(malformedHeader.getBody()).get("code").asText()).isEqualTo("INVALID_PARAMETER");

        ResponseEntity<String> unknownCurrency = postJson("/payments",
                body("amount", new BigDecimal("1.00"), "currency", "ZZZ"), accessToken, UUID.randomUUID().toString());
        assertThat(unknownCurrency.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(unknownCurrency.getBody()).get("code").asText()).isEqualTo("INVALID_REQUEST");

        ResponseEntity<String> zeroAmount = postJson("/payments",
                body("amount", BigDecimal.ZERO, "currency", "USD"), accessToken, UUID.randomUUID().toString());
        assertThat(zeroAmount.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(zeroAmount.getBody()).get("code").asText()).isEqualTo("VALIDATION_ERROR");

        ResponseEntity<String> created = postJson("/payments",
                body("amount", new BigDecimal("20.00"), "currency", "USD"), accessToken, UUID.randomUUID().toString());
        UUID paymentId = UUID.fromString(objectMapper.readTree(created.getBody()).get("id").asText());
        assertThat(postJson("/payments/" + paymentId + "/authorize", null, accessToken, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<String> captured = postJson("/payments/" + paymentId + "/capture", null, accessToken,
                UUID.randomUUID().toString());
        assertThat(captured.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(captured.getBody()).get("status").asText()).isEqualTo("CAPTURED");

        ResponseEntity<String> refunded = postJson("/payments/" + paymentId + "/refund",
                body("reason", "path refund"), accessToken, UUID.randomUUID().toString());
        assertThat(refunded.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(refunded.getBody()).get("status").asText()).isEqualTo("REFUNDED");
    }
}
