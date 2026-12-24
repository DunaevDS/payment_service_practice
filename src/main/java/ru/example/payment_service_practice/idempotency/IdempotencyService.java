package ru.example.payment_service_practice.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import ru.example.payment_service_practice.common.exception.IdempotencyConflictException;

/**
 * Сервис идемпотентности: захват ключа через INSERT ... ON CONFLICT DO NOTHING, сохранение и воспроизведение ответа.
 * Почему так: UNIQUE-ограничение и ON CONFLICT в одной транзакции с платежом дают атомарность без rollback-only,
 * в отличие от перехвата DataIntegrityViolationException в JPA; Redis не используется, чтобы не терять атомарность с БД.
 * Fingerprint (операция + пользователь + paymentId + тело) не даёт переиспользовать ключ для другого запроса и чужих данных.
 */
@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository repository;
    private final ObjectMapper objectMapper;

    @PersistenceContext
    private EntityManager entityManager;

    /** Создаёт сервис идемпотентности с репозиторием и сериализатором JSON. */
    public IdempotencyService(IdempotencyRecordRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * Пытается захватить Idempotency-Key в текущей транзакции.
     * При гонке PostgreSQL блокирует вставку до коммита конкурента и возвращает 0, не роняя транзакцию.
     *
     * @return true, если ключ захвачен впервые; false, если ключ уже существует
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryStart(UUID key, String operation, String requestHash) {
        int inserted = entityManager.createNativeQuery("""
                INSERT INTO idempotency_keys (idempotency_key, operation, request_hash, created_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
                .setParameter(1, key)
                .setParameter(2, operation)
                .setParameter(3, requestHash)
                .executeUpdate();
        return inserted == 1;
    }

    /**
     * Сохраняет успешный ответ в записи идемпотентности в рамках текущей транзакции.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(UUID key, int status, Object response) {
        String body;
        try {
            body = objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось сериализовать ответ для Idempotency-Key " + key, ex);
        }
        int updated = entityManager.createNativeQuery("""
                UPDATE idempotency_keys
                SET response_status = ?, response_body = ?
                WHERE idempotency_key = ?
                """)
                .setParameter(1, status)
                .setParameter(2, body)
                .setParameter(3, key)
                .executeUpdate();
        if (updated != 1) {
            throw new IllegalStateException("Запись идемпотентности не найдена при сохранении ответа: " + key);
        }
    }

    /**
     * Возвращает сохранённый ответ для повторного запроса с тем же ключом.
     * Если операция или тело запроса отличаются, выбрасывает IdempotencyConflictException.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T replay(UUID key, String operation, String requestHash, Class<T> responseType) {
        IdempotencyRecord record = repository.findByIdempotencyKey(key)
                .orElseThrow(() -> new IllegalStateException("Запись идемпотентности отсутствует: " + key));
        if (!record.getOperation().equals(operation) || !record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key уже использован для другой операции или другого тела запроса");
        }
        if (record.getResponseStatus() == null || record.getResponseBody() == null) {
            throw new IdempotencyConflictException(
                    "Операция с данным Idempotency-Key ещё выполняется, повторите запрос позже");
        }
        try {
            return objectMapper.readValue(record.getResponseBody(), responseType);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось десериализовать сохранённый ответ идемпотентности", ex);
        }
    }

    /**
     * Считает SHA-256 отпечаток запроса из операции, пользователя, платежа и тела.
     * Отпечаток защищает от повторного использования ключа с другим запросом.
     */
    public String fingerprint(String operation, UUID userId, UUID paymentId, Object body) {
        try {
            String source = objectMapper.writeValueAsString(new Object[] {operation, userId, paymentId, body});
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось вычислить отпечаток запроса", ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Алгоритм SHA-256 недоступен", ex);
        }
    }
}
