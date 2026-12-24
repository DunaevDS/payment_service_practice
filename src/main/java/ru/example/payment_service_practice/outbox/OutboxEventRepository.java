package ru.example.payment_service_practice.outbox;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Репозиторий Transactional Outbox.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Блокирует батч самых ранних неопубликованных событий, по одному головному событию на агрегат.
     * Условие NOT EXISTS не даёт второму экземпляру publisher обогнать ещё не опубликованное событие того же платежа,
     * а SKIP LOCKED позволяет разным экземплярам безопасно обрабатывать разные платежи параллельно.
     */
    @Query(value = """
            SELECT * FROM outbox_events o
            WHERE o.published_at IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM outbox_events prev
                  WHERE prev.aggregate_id = o.aggregate_id
                    AND prev.published_at IS NULL
                    AND prev.seq < o.seq
              )
            ORDER BY o.seq
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockPending(@Param("limit") int limit);

    /** Возвращает все события по идентификатору платежа в порядке создания. */
    List<OutboxEvent> findByAggregateIdOrderByCreatedAtAsc(UUID aggregateId);
}
