package ru.example.payment_service_practice.audit;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Репозиторий аудит-лога.
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** Возвращает записи аудита пользователя в порядке создания. */
    List<AuditLog> findByUserIdOrderByCreatedAtAsc(UUID userId);

    /** Возвращает записи аудита по имени действия. */
    List<AuditLog> findByActionOrderByCreatedAtAsc(String action);
}
