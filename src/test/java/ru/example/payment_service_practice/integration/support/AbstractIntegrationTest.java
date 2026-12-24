package ru.example.payment_service_practice.integration.support;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ru.example.payment_service_practice.auth.dto.RegisterRequest;

/**
 * Базовый класс интеграционных тестов: поднимает PostgreSQL, Kafka и Redis в Testcontainers один раз на JVM.
 * Почему так: идемпотентность, ON CONFLICT, FOR UPDATE SKIP LOCKED, REQUIRES_NEW, outbox и Kafka зависят от
 * реального поведения инфраструктуры, которое H2 и моки не воспроизводят. Контейнеры переиспользуются
 * Spring-контекстом между классами, а изоляция достигается уникальными email/ключами и фильтром по paymentId.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final String KAFKA_TOPIC = "payment-events";

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("payments")
                    .withUsername("payments")
                    .withPassword("payments");

    protected static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));

    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static {
        POSTGRES.start();
        KAFKA.start();
        REDIS.start();
    }

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected ObjectMapper objectMapper;

    /** Прокидывает адреса контейнеров и тестовые настройки в Spring-контекст. */
    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("app.jwt.secret", () -> "integration-test-secret-key-0123456789-abcdefghijklmnopqrstuvwxyz");
        registry.add("app.outbox.poll-interval-ms", () -> "100");
        registry.add("app.outbox.batch-size", () -> "50");
        registry.add("app.outbox.send-timeout-ms", () -> "5000");
        registry.add("app.settlement.delay", () -> "PT1S");
        registry.add("app.settlement.poll-interval-ms", () -> "200");
        registry.add("management.tracing.enabled", () -> "false");
        registry.add("logging.level.root", () -> "WARN");
    }

    /** Регистрирует нового пользователя через HTTP и возвращает разобранный ответ с токенами. */
    protected JsonNode registerUser(String email, String password) throws Exception {
        ResponseEntity<String> response = restTemplate.postForEntity("/register",
                new RegisterRequest(email, password), String.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new AssertionError("Регистрация не удалась: " + response.getStatusCode() + " " + response.getBody());
        }
        return objectMapper.readTree(response.getBody());
    }

    /** Выполняет POST с JSON-телом, Bearer-токеном и опциональным Idempotency-Key. */
    protected ResponseEntity<String> postJson(String path, Object body, String accessToken, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (accessToken != null) {
            headers.setBearerAuth(accessToken);
        }
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    /** Выполняет GET с Bearer-токеном и возвращает строковый ответ. */
    protected ResponseEntity<String> getWithToken(String path, String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        if (accessToken != null) {
            headers.setBearerAuth(accessToken);
        }
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    /** Создаёт JSON-объект из пар ключ-значение для тестовых тел запросов. */
    protected Map<String, Object> body(Object... pairs) {
        java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }
}
