package ru.example.payment_service_practice.payment;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.Timer;
import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditService;
import ru.example.payment_service_practice.common.exception.ResourceNotFoundException;
import ru.example.payment_service_practice.idempotency.IdempotencyService;
import ru.example.payment_service_practice.outbox.OutboxService;
import ru.example.payment_service_practice.outbox.PaymentEventType;
import ru.example.payment_service_practice.payment.dto.CreatePaymentRequest;
import ru.example.payment_service_practice.payment.dto.PaymentResponse;
import ru.example.payment_service_practice.security.AuthenticatedUser;

/**
 * Сервис платежей: создание, авторизация, capture, возврат и чтение.
 * Каждая мутирующая операция идемпотентна по Idempotency-Key, пишет событие в outbox и аудит в одной бизнес-транзакции.
 * Почему так: мутации читают платёж с FOR UPDATE, поэтому конкурирующие capture/refund/settlement сериализуются
 * (проигравший получает 409, а не 500); возврат поддерживается только полный, чтобы не усложнять state machine
 * статусом частичного возврата.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final String ENTITY_PAYMENT = "PAYMENT";
    private static final String OP_CREATE = "CREATE_PAYMENT";
    private static final String OP_AUTHORIZE = "AUTHORIZE_PAYMENT";
    private static final String OP_CAPTURE = "CAPTURE_PAYMENT";
    private static final String OP_REFUND = "REFUND_PAYMENT";

    private final PaymentRepository paymentRepository;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final PaymentMetrics metrics;
    private final Clock clock;

    /** Создаёт сервис платежей со всеми зависимостями. */
    public PaymentService(PaymentRepository paymentRepository, IdempotencyService idempotencyService,
            OutboxService outboxService, AuditService auditService, PaymentMetrics metrics, Clock clock) {
        this.paymentRepository = paymentRepository;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Создаёт платёж в состоянии CREATED.
     * Идемпотентность: при первом запросе ключ захватывается и сохраняется ответ; повтор возвращает сохранённый ответ,
     * а повтор с другим телом или операцией отклоняется с 409.
     */
    @Transactional
    public PaymentResponse create(UUID idempotencyKey, CreatePaymentRequest request, AuthenticatedUser principal) {
        Timer.Sample sample = metrics.startTimer();
        String fingerprint = idempotencyService.fingerprint(OP_CREATE, principal.id(), null, request);
        try {
            if (!idempotencyService.tryStart(idempotencyKey, OP_CREATE, fingerprint)) {
                PaymentResponse replay = idempotencyService.replay(idempotencyKey, OP_CREATE, fingerprint,
                        PaymentResponse.class);
                metrics.recordIdempotencyReplay("create");
                metrics.recordOperation("create", "replayed", sample);
                return replay;
            }
            String currency = MoneyNormalizer.normalizeCurrency(request.currency());
            BigDecimal amount = MoneyNormalizer.normalizeAmount(request.amount(), currency);
            Instant now = Instant.now(clock);
            Payment payment = new Payment(amount, currency, request.description(), principal.id(), now);
            paymentRepository.save(payment);
            outboxService.append(payment, PaymentEventType.PAYMENT_CREATED, null, now);
            PaymentResponse response = PaymentResponse.from(payment);
            idempotencyService.complete(idempotencyKey, 201, response);
            auditService.log(principal.id(), AuditAction.PAYMENT_CREATED, ENTITY_PAYMENT, payment.getId().toString(),
                    Map.of("amount", amount.toPlainString(), "currency", currency));
            metrics.recordOperation("create", "success", sample);
            log.info("Платёж создан: paymentId={}, amount={} {}", payment.getId(), amount, currency);
            return response;
        } catch (RuntimeException ex) {
            metrics.recordOperation("create", "failure", sample);
            throw ex;
        }
    }

    /** Переводит платёж CREATED → AUTHORIZED, пишет событие PAYMENT_AUTHORIZED в outbox и аудит. */
    @Transactional
    public PaymentResponse authorize(UUID idempotencyKey, UUID paymentId, AuthenticatedUser principal) {
        Timer.Sample sample = metrics.startTimer();
        String fingerprint = idempotencyService.fingerprint(OP_AUTHORIZE, principal.id(), paymentId, null);
        try {
            if (!idempotencyService.tryStart(idempotencyKey, OP_AUTHORIZE, fingerprint)) {
                PaymentResponse replay = idempotencyService.replay(idempotencyKey, OP_AUTHORIZE, fingerprint,
                        PaymentResponse.class);
                metrics.recordIdempotencyReplay("authorize");
                metrics.recordOperation("authorize", "replayed", sample);
                return replay;
            }
            Payment payment = loadOwnedPaymentForUpdate(paymentId, principal.id());
            Instant now = Instant.now(clock);
            payment.transitionTo(PaymentStatus.AUTHORIZED, now);
            outboxService.append(payment, PaymentEventType.PAYMENT_AUTHORIZED, null, now);
            PaymentResponse response = PaymentResponse.from(payment);
            idempotencyService.complete(idempotencyKey, 200, response);
            auditService.log(principal.id(), AuditAction.PAYMENT_AUTHORIZED, ENTITY_PAYMENT, paymentId.toString());
            metrics.recordOperation("authorize", "success", sample);
            log.info("Платёж авторизован: paymentId={}", paymentId);
            return response;
        } catch (RuntimeException ex) {
            metrics.recordOperation("authorize", "failure", sample);
            throw ex;
        }
    }

    /** Переводит платёж AUTHORIZED → CAPTURED, пишет событие PAYMENT_CAPTURED в outbox и аудит. */
    @Transactional
    public PaymentResponse capture(UUID idempotencyKey, UUID paymentId, AuthenticatedUser principal) {
        Timer.Sample sample = metrics.startTimer();
        String fingerprint = idempotencyService.fingerprint(OP_CAPTURE, principal.id(), paymentId, null);
        try {
            if (!idempotencyService.tryStart(idempotencyKey, OP_CAPTURE, fingerprint)) {
                PaymentResponse replay = idempotencyService.replay(idempotencyKey, OP_CAPTURE, fingerprint,
                        PaymentResponse.class);
                metrics.recordIdempotencyReplay("capture");
                metrics.recordOperation("capture", "replayed", sample);
                return replay;
            }
            Payment payment = loadOwnedPaymentForUpdate(paymentId, principal.id());
            Instant now = Instant.now(clock);
            payment.transitionTo(PaymentStatus.CAPTURED, now);
            outboxService.append(payment, PaymentEventType.PAYMENT_CAPTURED, null, now);
            PaymentResponse response = PaymentResponse.from(payment);
            idempotencyService.complete(idempotencyKey, 200, response);
            auditService.log(principal.id(), AuditAction.PAYMENT_CAPTURED, ENTITY_PAYMENT, paymentId.toString());
            metrics.recordOperation("capture", "success", sample);
            log.info("Платёж списан (capture): paymentId={}", paymentId);
            return response;
        } catch (RuntimeException ex) {
            metrics.recordOperation("capture", "failure", sample);
            throw ex;
        }
    }

    /**
     * Выполняет полный возврат платежа: CAPTURED/SETTLED → REFUNDED.
     * Частичный возврат не поддерживается; reason сохраняется в событии и аудите.
     */
    @Transactional
    public PaymentResponse refund(UUID idempotencyKey, UUID paymentId, String reason, AuthenticatedUser principal) {
        Timer.Sample sample = metrics.startTimer();
        String safeReason = reason == null || reason.isBlank() ? null : reason.trim();
        String fingerprint = idempotencyService.fingerprint(OP_REFUND, principal.id(), paymentId, safeReason);
        try {
            if (!idempotencyService.tryStart(idempotencyKey, OP_REFUND, fingerprint)) {
                PaymentResponse replay = idempotencyService.replay(idempotencyKey, OP_REFUND, fingerprint,
                        PaymentResponse.class);
                metrics.recordIdempotencyReplay("refund");
                metrics.recordOperation("refund", "replayed", sample);
                return replay;
            }
            Payment payment = loadOwnedPaymentForUpdate(paymentId, principal.id());
            Instant now = Instant.now(clock);
            payment.transitionTo(PaymentStatus.REFUNDED, now);
            outboxService.append(payment, PaymentEventType.PAYMENT_REFUNDED, safeReason, now);
            PaymentResponse response = PaymentResponse.from(payment);
            idempotencyService.complete(idempotencyKey, 200, response);
            auditService.log(principal.id(), AuditAction.PAYMENT_REFUNDED, ENTITY_PAYMENT, paymentId.toString(),
                    safeReason == null ? Map.of() : Map.of("reason", safeReason));
            metrics.recordOperation("refund", "success", sample);
            log.info("Платёж возвращён: paymentId={}", paymentId);
            return response;
        } catch (RuntimeException ex) {
            metrics.recordOperation("refund", "failure", sample);
            throw ex;
        }
    }

    /** Возвращает платёж пользователя; чужой платёж маскируется под отсутствующий. */
    @Transactional(readOnly = true)
    public PaymentResponse get(UUID paymentId, AuthenticatedUser principal) {
        return PaymentResponse.from(loadOwnedPayment(paymentId, principal.id()));
    }

    /** Загружает платёж без блокировки и проверяет, что он принадлежит пользователю (для чтения). */
    private Payment loadOwnedPayment(UUID paymentId, UUID userId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Платёж не найден: " + paymentId));
        if (!payment.getCreatedBy().equals(userId)) {
            throw new ResourceNotFoundException("Платёж не найден: " + paymentId);
        }
        return payment;
    }

    /**
     * Загружает платёж с блокировкой строки FOR UPDATE и проверяет владельца.
     * Конкурирующие мутации одного платежа выполняются последовательно: вторая видит уже закоммиченное состояние
     * и получает 409 INVALID_PAYMENT_STATE вместо OptimisticLockException/500.
     */
    private Payment loadOwnedPaymentForUpdate(UUID paymentId, UUID userId) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Платёж не найден: " + paymentId));
        if (!payment.getCreatedBy().equals(userId)) {
            throw new ResourceNotFoundException("Платёж не найден: " + paymentId);
        }
        return payment;
    }
}
