package ru.example.payment_service_practice.idempotency;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Репозиторий сохранённых идемпотентных ответов.
 */
public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, Long> {

    /** Ищет запись по Idempotency-Key. */
    Optional<IdempotencyRecord> findByIdempotencyKey(UUID idempotencyKey);
}
