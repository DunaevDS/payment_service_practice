package ru.example.payment_service_practice.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Сервис аудита. Пишет записи в отдельной транзакции REQUIRES_NEW, чтобы аудит сохранялся даже при откате бизнес-транзакции.
 * Почему так: REQUIRES_NEW фиксирует и успешные, и неуспешные попытки (включая неудачный вход) независимо от бизнес-транзакции;
 * выбран режим fail-closed — ошибка аудита откатывает операцию, чтобы платёж не прошёл без следа. Каждый вызов берёт
 * второе соединение из пула, поэтому пул БД имеет двукратный запас.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** Создаёт сервис аудита с репозиторием, сериализатором JSON и часами. */
    public AuditService(AuditLogRepository repository, ObjectMapper objectMapper, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Сохраняет запись аудита в новой транзакции (REQUIRES_NEW), независимой от бизнес-транзакции.
     * При ошибке аудита исключение пробрасывается вызывающему коду и откатывает бизнес-операцию (fail-closed):
     * платёж не проводится без записи в аудит. Вызов требует второго соединения из пула, поэтому пул должен
     * иметь запас (в конфигурации — 20 соединений при 10 одновременных запросах).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(UUID userId, AuditAction action, String entityType, String entityId, Map<String, Object> details) {
        String detailsJson = serialize(details);
        AuditLog entry = new AuditLog(userId, action.name(), entityType, entityId, detailsJson, Instant.now(clock));
        repository.save(entry);
        log.debug("Запись аудита сохранена: action={}, entityType={}, entityId={}", action, entityType, entityId);
    }

    /** Удобная перегрузка для аудита без дополнительных деталей. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(UUID userId, AuditAction action, String entityType, String entityId) {
        log(userId, action, entityType, entityId, Map.of());
    }

    /** Данные одной записи для пакетного аудита. */
    public record AuditEntry(UUID userId, AuditAction action, String entityType, String entityId,
            Map<String, Object> details) {
    }

    /**
     * Сохраняет весь пакет аудита в одной независимой транзакции вместо отдельной транзакции на запись.
     * При ошибке откатывается весь пакет, а исключение передаётся вызывающему коду для отката бизнес-транзакции.
     * Hibernate выполняет INSERT по одному из-за IDENTITY, но использует одно соединение для всего пакета.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logAll(List<AuditEntry> entries) {
        List<AuditLog> auditLogs = entries.stream()
                .map(entry -> new AuditLog(entry.userId(), entry.action().name(), entry.entityType(), entry.entityId(),
                        serialize(entry.details()), Instant.now(clock)))
                .toList();
        repository.saveAll(auditLogs);
        for (AuditEntry entry : entries) {
            log.debug("Запись аудита сохранена: action={}, entityType={}, entityId={}",
                    entry.action(), entry.entityType(), entry.entityId());
        }
    }

    /** Сериализует детали действия в JSON; при ошибке сохраняет строковое представление. */
    private String serialize(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JsonProcessingException ex) {
            log.warn("Не удалось сериализовать детали аудита, сохранено строковое представление", ex);
            return details.toString();
        }
    }
}
