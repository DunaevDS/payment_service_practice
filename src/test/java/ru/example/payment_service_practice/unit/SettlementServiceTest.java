package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditService;
import ru.example.payment_service_practice.audit.AuditService.AuditEntry;
import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.outbox.OutboxEvent;
import ru.example.payment_service_practice.outbox.OutboxService;
import ru.example.payment_service_practice.outbox.PaymentEventType;
import ru.example.payment_service_practice.payment.Payment;
import ru.example.payment_service_practice.payment.PaymentMetrics;
import ru.example.payment_service_practice.payment.PaymentRepository;
import ru.example.payment_service_practice.payment.PaymentStatus;
import ru.example.payment_service_practice.payment.SettlementService;

/**
 * Unit-тесты SettlementService: батчевый аудит, отложенная отчётность по итогу транзакции и обработка сбоев.
 */
@ExtendWith(MockitoExtension.class)
class SettlementServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Duration SETTLEMENT_DELAY = Duration.ofSeconds(30);
    private static final int BATCH_SIZE = 100;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private OutboxService outboxService;

    @Mock
    private AuditService auditService;

    @Mock
    private PaymentMetrics metrics;

    private SettlementService service;
    private ListAppender<ILoggingEvent> logAppender;
    private Logger settlementLogger;

    /** Настраивает сервис с моками, фиксированным временем и перехватчиком логов. */
    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getSettlement().setDelay(SETTLEMENT_DELAY);
        properties.getSettlement().setBatchSize(BATCH_SIZE);
        service = new SettlementService(paymentRepository, outboxService, auditService, metrics, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));

        settlementLogger = (Logger) LoggerFactory.getLogger(SettlementService.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        settlementLogger.addAppender(logAppender);
    }

    /** Снимает синхронизацию транзакции и отцепляет перехватчик логов, чтобы состояние не текло между тестами. */
    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        settlementLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    /** Создаёт платёж в статусе CAPTURED, готовый к settlement. */
    private Payment capturedPayment(UUID createdBy) {
        Payment payment = new Payment(new BigDecimal("10.00"), "USD", "Тестовый платёж", createdBy,
                NOW.minusSeconds(60));
        payment.transitionTo(PaymentStatus.AUTHORIZED, NOW.minusSeconds(50));
        payment.transitionTo(PaymentStatus.CAPTURED, NOW.minusSeconds(40));
        return payment;
    }

    /** При успешном батче аудит и outbox пишутся сразу, а success-метрики и логи — только после afterCommit. */
    @Test
    @SuppressWarnings("unchecked")
    void settlesBatchAndReportsSuccessOnlyAfterCommit() {
        UUID firstUser = UUID.randomUUID();
        UUID secondUser = UUID.randomUUID();
        Payment first = capturedPayment(firstUser);
        Payment second = capturedPayment(secondUser);
        when(paymentRepository.lockCapturedForSettlement(NOW.minus(SETTLEMENT_DELAY), BATCH_SIZE))
                .thenReturn(List.of(first, second));
        TransactionSynchronizationManager.initSynchronization();

        service.settleDuePayments();

        verify(paymentRepository).lockCapturedForSettlement(NOW.minus(SETTLEMENT_DELAY), BATCH_SIZE);
        verify(outboxService).append(first, PaymentEventType.PAYMENT_SETTLED, null, NOW);
        verify(outboxService).append(second, PaymentEventType.PAYMENT_SETTLED, null, NOW);

        ArgumentCaptor<List<AuditEntry>> auditCaptor = ArgumentCaptor.forClass(List.class);
        verify(auditService, times(1)).logAll(auditCaptor.capture());
        assertThat(auditCaptor.getValue()).containsExactly(
                new AuditEntry(firstUser, AuditAction.PAYMENT_SETTLED, "PAYMENT", first.getId().toString(),
                        Map.of("status", PaymentStatus.SETTLED.name())),
                new AuditEntry(secondUser, AuditAction.PAYMENT_SETTLED, "PAYMENT", second.getId().toString(),
                        Map.of("status", PaymentStatus.SETTLED.name())));

        assertThat(first.getStatus()).isEqualTo(PaymentStatus.SETTLED);
        assertThat(first.getSettledAt()).isEqualTo(NOW);
        assertThat(second.getStatus()).isEqualTo(PaymentStatus.SETTLED);
        assertThat(second.getSettledAt()).isEqualTo(NOW);

        // До коммита success-метрики и логи не фиксируются.
        verify(metrics, never()).recordOperation(anyString(), anyString(), anyLong());
        assertThat(logAppender.list).isEmpty();

        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        assertThat(synchronizations).hasSize(1);
        synchronizations.forEach(TransactionSynchronization::afterCommit);

        verify(metrics, times(2)).recordOperation(eq("settle"), eq("success"), anyLong());
        verify(metrics, never()).recordOperation(anyString(), eq("failure"), anyLong());
        List<String> messages = logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0)).contains(first.getId().toString());
        assertThat(messages.get(1)).contains(second.getId().toString());
    }

    /** При сбое на втором платеже аудит первого пишется до проброса, failure-метрики не дублируются при откате. */
    @Test
    @SuppressWarnings("unchecked")
    void failureOnSecondPaymentAuditsProcessedPaymentAndDoesNotDuplicateFailureMetrics() {
        UUID firstUser = UUID.randomUUID();
        Payment first = capturedPayment(firstUser);
        Payment second = capturedPayment(UUID.randomUUID());
        when(paymentRepository.lockCapturedForSettlement(NOW.minus(SETTLEMENT_DELAY), BATCH_SIZE))
                .thenReturn(List.of(first, second));
        RuntimeException outboxFailure = new RuntimeException("outbox недоступен");
        when(outboxService.append(any(Payment.class), eq(PaymentEventType.PAYMENT_SETTLED), isNull(), eq(NOW)))
                .thenReturn(mock(OutboxEvent.class))
                .thenThrow(outboxFailure);
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(service::settleDuePayments)
                .isSameAs(outboxFailure);

        verify(outboxService, times(2)).append(any(Payment.class), eq(PaymentEventType.PAYMENT_SETTLED), isNull(),
                eq(NOW));
        ArgumentCaptor<List<AuditEntry>> auditCaptor = ArgumentCaptor.forClass(List.class);
        verify(auditService, times(1)).logAll(auditCaptor.capture());
        assertThat(auditCaptor.getValue())
                .containsExactly(new AuditEntry(firstUser, AuditAction.PAYMENT_SETTLED, "PAYMENT",
                        first.getId().toString(), Map.of("status", PaymentStatus.SETTLED.name())))
                .noneMatch(entry -> entry.entityId().equals(second.getId().toString()));

        // При активной синхронизации метрики фиксируются только по завершению транзакции.
        verify(metrics, never()).recordOperation(anyString(), anyString(), anyLong());
        assertThat(logAppender.list).isEmpty();

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        // По одному failure на попытку (2 попытки), без дублирования в catch и afterCompletion.
        verify(metrics, times(2)).recordOperation(eq("settle"), eq("failure"), anyLong());
        verify(metrics, never()).recordOperation(anyString(), eq("success"), anyLong());
        assertThat(logAppender.list).isEmpty();
    }

    /** Сбой пакетного аудита после успешного цикла пробрасывается и не фиксирует success-метрики. */
    @Test
    @SuppressWarnings("unchecked")
    void auditFailureAfterCyclePropagatesAndDoesNotRecordSuccessMetrics() {
        Payment first = capturedPayment(UUID.randomUUID());
        Payment second = capturedPayment(UUID.randomUUID());
        when(paymentRepository.lockCapturedForSettlement(NOW.minus(SETTLEMENT_DELAY), BATCH_SIZE))
                .thenReturn(List.of(first, second));
        RuntimeException auditFailure = new RuntimeException("аудит недоступен");
        doThrow(auditFailure).when(auditService).logAll(any());
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(service::settleDuePayments)
                .isSameAs(auditFailure);

        ArgumentCaptor<List<AuditEntry>> auditCaptor = ArgumentCaptor.forClass(List.class);
        verify(auditService, times(1)).logAll(auditCaptor.capture());
        assertThat(auditCaptor.getValue()).hasSize(2);
        verify(metrics, never()).recordOperation(anyString(), anyString(), anyLong());
        assertThat(logAppender.list).isEmpty();

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(metrics, never()).recordOperation(anyString(), eq("success"), anyLong());
        verify(metrics, times(2)).recordOperation(eq("settle"), eq("failure"), anyLong());
        assertThat(logAppender.list).isEmpty();
    }
}
