package ru.example.payment_service_practice.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.Timer;
import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditService;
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
     */
    @Scheduled(fixedDelayString = "${app.settlement.poll-interval-ms:1000}")
    @Transactional
    public void settleDuePayments() {
        Instant now = Instant.now(clock);
        Instant cutoff = now.minus(properties.getSettlement().getDelay());
        List<Payment> payments = paymentRepository.lockCapturedForSettlement(cutoff,
                properties.getSettlement().getBatchSize());
        for (Payment payment : payments) {
            Timer.Sample sample = metrics.startTimer();
            try {
                payment.transitionTo(PaymentStatus.SETTLED, now);
                outboxService.append(payment, PaymentEventType.PAYMENT_SETTLED, null, now);
                auditService.log(payment.getCreatedBy(), AuditAction.PAYMENT_SETTLED, ENTITY_PAYMENT,
                        payment.getId().toString(), Map.of("status", PaymentStatus.SETTLED.name()));
                metrics.recordOperation("settle", "success", sample);
                log.info("Платёж переведён в SETTLED: paymentId={}", payment.getId());
            } catch (RuntimeException ex) {
                metrics.recordOperation("settle", "failure", sample);
                throw ex;
            }
        }
    }
}
