package ru.example.payment_service_practice.common;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.MDC;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import ru.example.payment_service_practice.common.exception.AuthenticationFailedException;
import ru.example.payment_service_practice.common.exception.DuplicateEmailException;
import ru.example.payment_service_practice.common.exception.IdempotencyConflictException;
import ru.example.payment_service_practice.common.exception.InvalidPaymentStateException;
import ru.example.payment_service_practice.common.exception.InvalidRequestException;
import ru.example.payment_service_practice.common.exception.InvalidTokenException;
import ru.example.payment_service_practice.common.exception.ResourceNotFoundException;

/**
 * Глобальный обработчик исключений: преобразует ошибки в единый JSON-формат ApiError.
 * Почему так: единый контракт ошибок с traceId упрощает клиентов и диагностику; коды 400/401/403/404/405/409/415
 * сохраняют HTTP-семантику вместо сведения всех сбоев к 500.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Обрабатывает ошибки валидации тела запроса и возвращает список полей с нарушениями. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Ошибка валидации запроса", request, fields);
    }

    /** Обрабатывает нарушения ограничений параметров запроса. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> handleConstraintViolation(ConstraintViolationException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", ex.getMessage(), request, null);
    }

    /** Обрабатывает отсутствие обязательного заголовка, например Idempotency-Key. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> handleMissingHeader(MissingRequestHeaderException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "MISSING_HEADER",
                "Отсутствует обязательный заголовок: " + ex.getHeaderName(), request, null);
    }

    /** Обрабатывает неверный формат параметра пути или заголовка, в том числе невалидный UUID. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                "Некорректное значение параметра: " + ex.getName(), request, null);
    }

    /** Обрабатывает нечитаемое или отсутствующее JSON-тело запроса. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException ex,
            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_BODY", "Некорректное тело запроса", request, null);
    }

    /** Обрабатывает семантически некорректный запрос. */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(InvalidRequestException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", ex.getMessage(), request, null);
    }

    /** Обрабатывает отсутствие ресурса. */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage(), request, null);
    }

    /** Обрабатывает запрещённый переход состояния платежа. */
    @ExceptionHandler(InvalidPaymentStateException.class)
    public ResponseEntity<ApiError> handleInvalidState(InvalidPaymentStateException ex,
            HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "INVALID_PAYMENT_STATE", ex.getMessage(), request, null);
    }

    /** Обрабатывает повторное использование Idempotency-Key с другим запросом. */
    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ApiError> handleIdempotencyConflict(IdempotencyConflictException ex,
            HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", ex.getMessage(), request, null);
    }

    /** Обрабатывает попытку регистрации с занятым email. */
    @ExceptionHandler(DuplicateEmailException.class)
    public ResponseEntity<ApiError> handleDuplicateEmail(DuplicateEmailException ex,
            HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", ex.getMessage(), request, null);
    }

    /** Обрабатывает неверные учётные данные. */
    @ExceptionHandler(AuthenticationFailedException.class)
    public ResponseEntity<ApiError> handleAuthenticationFailed(AuthenticationFailedException ex,
            HttpServletRequest request) {
        return build(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", ex.getMessage(), request, null);
    }

    /** Обрабатывает недействительные токены. */
    @ExceptionHandler(InvalidTokenException.class)
    public ResponseEntity<ApiError> handleInvalidToken(InvalidTokenException ex, HttpServletRequest request) {
        return build(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", ex.getMessage(), request, null);
    }

    /** Обрабатывает неподдерживаемый HTTP-метод как 405 с заголовком Allow. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }
        ApiError error = new ApiError(Instant.now(), HttpStatus.METHOD_NOT_ALLOWED.value(), "METHOD_NOT_ALLOWED",
                "HTTP-метод не поддерживается для данного ресурса", request.getRequestURI(), MDC.get("traceId"), null);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(headers).body(error);
    }

    /** Обрабатывает неподдерживаемый Content-Type как 415. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
            HttpServletRequest request) {
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Неподдерживаемый Content-Type запроса", request, null);
    }

    /** Обрабатывает конфликт блокировок/оптимистических версий в БД как 409, а не 500. */
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<ApiError> handleConcurrencyFailure(ConcurrencyFailureException ex,
            HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION",
                "Платёж изменён параллельно, повторите запрос", request, null);
    }

    /** Страхует от гонок уникальности в БД, не перехваченных бизнес-логикой. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleDataIntegrity(DataIntegrityViolationException ex,
            HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "DATA_CONFLICT", "Конфликт данных при сохранении", request, null);
    }

    /** Обрабатывает запрос к несуществующему пути как 404, а не 500. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", "Ресурс не найден", request, null);
    }

    /** Обрабатывает все непредвиденные ошибки, не раскрывая детали клиенту. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex, HttpServletRequest request) {
        org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class)
                .error("Необработанная ошибка запроса {}", request.getRequestURI(), ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Внутренняя ошибка сервера", request, null);
    }

    /** Собирает ResponseEntity с ApiError и текущим traceId из MDC. */
    private ResponseEntity<ApiError> build(HttpStatus status, String code, String message,
            HttpServletRequest request, Map<String, String> fieldErrors) {
        ApiError body = new ApiError(Instant.now(), status.value(), code, message,
                request.getRequestURI(), MDC.get("traceId"), fieldErrors);
        return ResponseEntity.status(status).body(body);
    }
}
