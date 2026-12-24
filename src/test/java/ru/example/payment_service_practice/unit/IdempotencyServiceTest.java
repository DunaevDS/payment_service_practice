package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import ru.example.payment_service_practice.common.exception.IdempotencyConflictException;
import ru.example.payment_service_practice.idempotency.IdempotencyRecord;
import ru.example.payment_service_practice.idempotency.IdempotencyRecordRepository;
import ru.example.payment_service_practice.idempotency.IdempotencyService;
import ru.example.payment_service_practice.payment.PaymentStatus;
import ru.example.payment_service_practice.payment.dto.PaymentResponse;

/**
 * Unit-тесты IdempotencyService: захват ключа, отпечаток запроса и воспроизведение ответа.
 */
@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    @Mock
    private IdempotencyRecordRepository repository;

    @Mock
    private EntityManager entityManager;

    @Mock
    private Query query;

    private ObjectMapper objectMapper;
    private IdempotencyService service;

    /** Создаёт сервис с моками репозитория и EntityManager и реальным ObjectMapper. */
    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        service = new IdempotencyService(repository, objectMapper);
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
    }

    /** Настраивает цепочку native query: createNativeQuery -> setParameter -> executeUpdate возвращает заданное значение. */
    private void stubNativeUpdate(int updated) {
        when(entityManager.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyInt(), any())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(updated);
    }

    /** Проверяет, что tryStart возвращает true при вставке новой записи (executeUpdate == 1). */
    @Test
    void tryStartReturnsTrueWhenKeyInserted() {
        UUID key = UUID.randomUUID();
        stubNativeUpdate(1);

        boolean started = service.tryStart(key, "capture", "hash-1");

        assertThat(started).isTrue();
        verify(query).setParameter(1, key);
        verify(query).setParameter(2, "capture");
        verify(query).setParameter(3, "hash-1");
        verify(query).executeUpdate();
    }

    /** Проверяет, что tryStart возвращает false при конфликте ключа (executeUpdate == 0). */
    @Test
    void tryStartReturnsFalseWhenKeyAlreadyExists() {
        stubNativeUpdate(0);

        boolean started = service.tryStart(UUID.randomUUID(), "capture", "hash-1");

        assertThat(started).isFalse();
        verify(query).executeUpdate();
    }

    /** Проверяет, что fingerprint детерминирован для одинаковых аргументов и имеет длину 64 hex-символа. */
    @Test
    void fingerprintIsDeterministicForSameArguments() {
        UUID userId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", "10.00");
        body.put("currency", "USD");

        String first = service.fingerprint("capture", userId, paymentId, body);
        String second = service.fingerprint("capture", userId, paymentId, body);

        assertThat(first).isEqualTo(second).hasSize(64).matches("[0-9a-f]{64}");
    }

    /** Проверяет, что fingerprint различается при изменении операции, пользователя, платежа или тела. */
    @Test
    void fingerprintDiffersForDifferentArguments() {
        UUID userId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", "10.00");
        body.put("currency", "USD");
        Map<String, Object> otherBody = new LinkedHashMap<>();
        otherBody.put("amount", "20.00");
        otherBody.put("currency", "USD");

        String base = service.fingerprint("capture", userId, paymentId, body);

        assertThat(service.fingerprint("refund", userId, paymentId, body)).isNotEqualTo(base);
        assertThat(service.fingerprint("capture", UUID.randomUUID(), paymentId, body)).isNotEqualTo(base);
        assertThat(service.fingerprint("capture", userId, UUID.randomUUID(), body)).isNotEqualTo(base);
        assertThat(service.fingerprint("capture", userId, paymentId, otherBody)).isNotEqualTo(base);
    }

    /** Проверяет, что replay читает сохранённый JSON и возвращает объект PaymentResponse. */
    @Test
    void replayReturnsStoredResponse() throws Exception {
        UUID key = UUID.randomUUID();
        PaymentResponse expected = new PaymentResponse(
                UUID.randomUUID(), PaymentStatus.CAPTURED, new BigDecimal("10.00"), "USD", "Оплата",
                NOW, NOW.plusSeconds(5), NOW.plusSeconds(1), NOW.plusSeconds(5), null, null);
        String body = objectMapper.writeValueAsString(expected);
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(record.getOperation()).thenReturn("capture");
        when(record.getRequestHash()).thenReturn("hash-1");
        when(record.getResponseStatus()).thenReturn(200);
        when(record.getResponseBody()).thenReturn(body);
        when(repository.findByIdempotencyKey(key)).thenReturn(Optional.of(record));

        PaymentResponse actual = service.replay(key, "capture", "hash-1", PaymentResponse.class);

        assertThat(actual).isEqualTo(expected);
    }

    /** Проверяет, что replay с другим fingerprint (телом или операцией) бросает IdempotencyConflictException. */
    @Test
    void replayThrowsConflictWhenFingerprintMismatch() {
        UUID key = UUID.randomUUID();
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(record.getOperation()).thenReturn("capture");
        when(record.getRequestHash()).thenReturn("hash-1");
        when(repository.findByIdempotencyKey(key)).thenReturn(Optional.of(record));

        assertThatThrownBy(() -> service.replay(key, "capture", "hash-2", PaymentResponse.class))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("Idempotency-Key");
        assertThatThrownBy(() -> service.replay(key, "refund", "hash-1", PaymentResponse.class))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    /** Проверяет, что replay по ещё выполняющейся операции (нет сохранённого ответа) бросает конфликт. */
    @Test
    void replayThrowsConflictWhenResponseNotReady() {
        UUID key = UUID.randomUUID();
        IdempotencyRecord record = mock(IdempotencyRecord.class);
        when(record.getOperation()).thenReturn("capture");
        when(record.getRequestHash()).thenReturn("hash-1");
        when(repository.findByIdempotencyKey(key)).thenReturn(Optional.of(record));

        assertThatThrownBy(() -> service.replay(key, "capture", "hash-1", PaymentResponse.class))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("выполняется");
    }

    /** Проверяет, что replay при отсутствии записи бросает IllegalStateException. */
    @Test
    void replayThrowsWhenRecordMissing() {
        UUID key = UUID.randomUUID();
        when(repository.findByIdempotencyKey(key)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.replay(key, "capture", "hash-1", PaymentResponse.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("отсутствует");
    }
}
