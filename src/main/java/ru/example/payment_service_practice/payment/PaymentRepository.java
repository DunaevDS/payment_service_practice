package ru.example.payment_service_practice.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Репозиторий платежей.
 */
public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /**
     * Загружает платёж с пессимистической блокировкой строки (SELECT ... FOR UPDATE).
     * Сериализует конкурирующие мутации (capture/refund/settlement) одного платежа.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    java.util.Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Блокирует батч платежей в статусе CAPTURED для перевода в SETTLED.
     * SKIP LOCKED позволяет нескольким экземплярам сервиса обрабатывать settlement параллельно.
     */
    @Query(value = """
            SELECT * FROM payments
            WHERE status = 'CAPTURED' AND captured_at <= :cutoff
            ORDER BY captured_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Payment> lockCapturedForSettlement(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
