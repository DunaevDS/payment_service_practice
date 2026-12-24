package ru.example.payment_service_practice.common;

import java.io.IOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Фильтр структурного логирования HTTP-запросов: кладёт requestId, метод и путь в MDC и пишет итоговую запись.
 * Почему так: JSON-логи (logback-spring.xml + Logstash encoder) с traceId/spanId/requestId из MDC удобно
 * индексировать в ELK/Loki; Micrometer Tracing + Brave + Zipkin дают распределённый трейс, а traceId возвращается
 * в ApiError. Kafka-спан outbox начинается в планировщике, поэтому с HTTP-запросом событие связывают paymentId/eventId.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    /** Обрабатывает запрос, измеряет длительность и логирует результат в JSON-лог. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String requestId = UUID.randomUUID().toString().substring(0, 8);
        MDC.put("requestId", requestId);
        MDC.put("httpMethod", request.getMethod());
        MDC.put("httpPath", request.getRequestURI());
        long start = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            log.atInfo()
                    .addKeyValue("durationMs", durationMs)
                    .addKeyValue("httpStatus", response.getStatus())
                    .log("HTTP request completed");
            MDC.remove("requestId");
            MDC.remove("httpMethod");
            MDC.remove("httpPath");
        }
    }
}
