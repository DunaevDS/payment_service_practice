package ru.example.payment_service_practice.payment;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import ru.example.payment_service_practice.payment.dto.CapturePaymentRequest;
import ru.example.payment_service_practice.payment.dto.CreatePaymentRequest;
import ru.example.payment_service_practice.payment.dto.PaymentResponse;
import ru.example.payment_service_practice.payment.dto.RefundPaymentRequest;
import ru.example.payment_service_practice.payment.dto.RefundReasonRequest;
import ru.example.payment_service_practice.security.AuthenticatedUser;

/**
 * REST-контроллер платежей: POST /payments, /capture, /refund (и path-варианты), а также authorize и чтение платежа.
 */
@RestController
public class PaymentController {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final PaymentService paymentService;

    /** Создаёт контроллер с сервисом платежей. */
    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    /** Создаёт платёж в состоянии CREATED; обязателен UUID-заголовок Idempotency-Key. */
    @PostMapping("/payments")
    public ResponseEntity<PaymentResponse> create(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentService.create(idempotencyKey, request, principal));
    }

    /** Авторизует платёж: CREATED → AUTHORIZED. */
    @PostMapping("/payments/{paymentId}/authorize")
    public ResponseEntity<PaymentResponse> authorize(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @PathVariable UUID paymentId,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(paymentService.authorize(idempotencyKey, paymentId, principal));
    }

    /** Списывает платёж по path-эндпоинту: AUTHORIZED → CAPTURED. */
    @PostMapping("/payments/{paymentId}/capture")
    public ResponseEntity<PaymentResponse> captureByPath(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @PathVariable UUID paymentId,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(paymentService.capture(idempotencyKey, paymentId, principal));
    }

    /** Списывает платёж через корневой POST /capture с paymentId в теле запроса. */
    @PostMapping("/capture")
    public ResponseEntity<PaymentResponse> capture(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @Valid @RequestBody CapturePaymentRequest request,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(paymentService.capture(idempotencyKey, request.paymentId(), principal));
    }

    /** Возвращает платёж по path-эндпоинту; тело с reason необязательно. */
    @PostMapping("/payments/{paymentId}/refund")
    public ResponseEntity<PaymentResponse> refundByPath(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @PathVariable UUID paymentId,
            @Valid @RequestBody(required = false) RefundReasonRequest request,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        String reason = request == null ? null : request.reason();
        return ResponseEntity.ok(paymentService.refund(idempotencyKey, paymentId, reason, principal));
    }

    /** Возвращает платёж через корневой POST /refund с paymentId и reason в теле запроса. */
    @PostMapping("/refund")
    public ResponseEntity<PaymentResponse> refund(
            @RequestHeader(IDEMPOTENCY_HEADER) UUID idempotencyKey,
            @Valid @RequestBody RefundPaymentRequest request,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(
                paymentService.refund(idempotencyKey, request.paymentId(), request.reason(), principal));
    }

    /** Возвращает текущее состояние платежа владельца. */
    @GetMapping("/payments/{paymentId}")
    public ResponseEntity<PaymentResponse> get(
            @PathVariable UUID paymentId,
            @AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(paymentService.get(paymentId, principal));
    }
}
