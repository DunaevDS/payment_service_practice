package ru.example.payment_service_practice.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditService;
import ru.example.payment_service_practice.audit.AuditService.AuditEntry;
import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.outbox.OutboxService;
import ru.example.payment_service_practice.outbox.PaymentEventType;

/**
 * Фоновый процесс settlement: переводит созревшие платежи CAPTURED → SETTLED и пишет события в outbox.
 */
@Service
public class SettlementService {

    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);
    private static final String ENTITY_PAYMENT = "PAYMENT";

    private final PaymentRepository paymentRepository;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final PaymentMetrics metrics;
    private final AppProperties properties;
    private final Clock clock;

    /** Создаёт сервис settlement с зависимостями и настройками задержки. */
    public SettlementService(PaymentRepository paymentRepository, OutboxService outboxService,
            AuditService auditService, PaymentMetrics metrics, AppProperties properties, Clock clock) {
        this.paymentRepository = paymentRepository;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Запускается по расписанию: блокирует подходящие платежи CAPTURED и переводит их в SETTLED.
     * SKIP LOCKED и транзакция на батч не дают нескольким инстансам обработать один платёж дважды.
     * Аудит пишется в одной независимой транзакции, в том числе для уже обработанных платежей при сбое в цикле.
     * Ошибка аудита откатывает изменения платежей и записи outbox. Метрики и логи учитывают итог транзакции.
     */
    @Scheduled(fixedDelayString = "${app.settlement.poll-interval-ms:1000}")
    @Transactional
    public void settleDuePayments() {
        Instant now = Instant.now(clock);
        Instant cutoff = now.minus(properties.getSettlement().getDelay());
        List<Payment> payments = paymentRepository.lockCapturedForSettlement(cutoff,
                properties.getSettlement().getBatchSize());
        if (payments.isEmpty()) {
            return;
        }

        List<SettlementAttempt> attempts = new ArrayList<>(payments.size());
        boolean synchronizationActive = TransactionSynchronizationManager.isSynchronizationActive();
        if (synchronizationActive) {
            registerOutcomeReporting(attempts);
        }

        try {
            List<AuditEntry> auditEntries = prepareSettlement(payments, now, attempts);
            auditService.logAll(auditEntries);
        } catch (RuntimeException | Error ex) {
            if (!synchronizationActive) {
                recordFailures(attempts);
            }
            throw ex;
        }
    }

    private List<AuditEntry> prepareSettlement(List<Payment> payments, Instant now, List<SettlementAttempt> attempts) {
        List<AuditEntry> auditEntries = new ArrayList<>(payments.size());
        try {
            for (Payment payment : payments) {
                UUID paymentId = payment.getId();
                long startedAt = System.nanoTime();
                try {
                    payment.transitionTo(PaymentStatus.SETTLED, now);
                    outboxService.append(payment, PaymentEventType.PAYMENT_SETTLED, null, now);
                    auditEntries.add(new AuditEntry(payment.getCreatedBy(), AuditAction.PAYMENT_SETTLED, ENTITY_PAYMENT,
                            paymentId.toString(), Map.of("status", PaymentStatus.SETTLED.name())));
                } finally {
                    attempts.add(new SettlementAttempt(paymentId, System.nanoTime() - startedAt));
                }
            }
        } catch (RuntimeException | Error ex) {
            if (!auditEntries.isEmpty()) {
                try {
                    auditService.logAll(auditEntries);
                } catch (RuntimeException | Error auditException) {
                    if (auditException != ex) {
                        ex.addSuppressed(auditException);
                    }
                }
            }
            throw ex;
        }
        return auditEntries;
    }

    private void registerOutcomeReporting(List<SettlementAttempt> attempts) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (SettlementAttempt attempt : attempts) {
                    metrics.recordOperation("settle", "success", attempt.durationNanos());
                    log.info("Платёж переведён в SETTLED: paymentId={}", attempt.paymentId());
                }
            }

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    recordFailures(attempts);
                }
            }
        });
    }

    private void recordFailures(List<SettlementAttempt> attempts) {
        for (SettlementAttempt attempt : attempts) {
            metrics.recordOperation("settle", "failure", attempt.durationNanos());
        }
    }

    private record SettlementAttempt(UUID paymentId, long durationNanos) {
    }
}
