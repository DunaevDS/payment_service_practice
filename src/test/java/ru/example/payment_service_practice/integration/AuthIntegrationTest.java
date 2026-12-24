package ru.example.payment_service_practice.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.fasterxml.jackson.databind.JsonNode;

import ru.example.payment_service_practice.audit.AuditLog;
import ru.example.payment_service_practice.audit.AuditLogRepository;
import ru.example.payment_service_practice.integration.support.AbstractIntegrationTest;
import ru.example.payment_service_practice.security.JwtService;
import ru.example.payment_service_practice.security.RefreshClaims;

/**
 * Интеграционные тесты Spring Security: BCrypt, JWT access/refresh, Redis TTL, ротация и logout.
 */
class AuthIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private ru.example.payment_service_practice.auth.UserRepository userRepository;

    /** Проверяет, что пароль хранится в BCrypt, а refresh jti лежит в Redis с TTL около 7 дней. */
    @Test
    void registerStoresBcryptHashAndRefreshTokenInRedisWithTtl() throws Exception {
        String email = "bcrypt-" + UUID.randomUUID() + "@example.com";
        String rawPassword = "Password123!";
        JsonNode tokens = registerUser(email, rawPassword);

        RefreshClaims claims = jwtService.parseRefreshToken(tokens.get("refreshToken").asText());
        String redisKey = "auth:refresh:" + claims.jti();
        assertThat(redisTemplate.hasKey(redisKey)).isTrue();
        Long ttl = redisTemplate.getExpire(redisKey, TimeUnit.SECONDS);
        assertThat(ttl).isNotNull().isBetween(600_000L, 604_800L);

        String storedHash = userRepository.findByEmail(email).orElseThrow().getPasswordHash();
        assertThat(storedHash).startsWith("$2").isNotEqualTo(rawPassword);
        assertThat(passwordEncoder.matches(rawPassword, storedHash)).isTrue();

        JsonNode accessClaims = objectMapper.readTree(java.util.Base64.getUrlDecoder()
                .decode(tokens.get("accessToken").asText().split("\\.")[1]));
        long lifetimeSeconds = accessClaims.get("exp").asLong() - accessClaims.get("iat").asLong();
        assertThat(lifetimeSeconds).isEqualTo(900L);
        JsonNode refreshPayload = objectMapper.readTree(java.util.Base64.getUrlDecoder()
                .decode(tokens.get("refreshToken").asText().split("\\.")[1]));
        long refreshLifetimeSeconds = refreshPayload.get("exp").asLong() - refreshPayload.get("iat").asLong();
        assertThat(refreshLifetimeSeconds).isEqualTo(604_800L);
    }

    /** Проверяет login, /me, ротацию refresh-токена, повторное использование старого токена и logout. */
    @Test
    void loginMeRefreshRotationAndLogoutLifecycle() throws Exception {
        String email = "auth-" + UUID.randomUUID() + "@example.com";
        registerUser(email, "Password123!");

        ResponseEntity<String> badLogin = postJson("/login",
                body("email", email, "password", "WrongPassword"), null, null);
        assertThat(badLogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(objectMapper.readTree(badLogin.getBody()).get("code").asText()).isEqualTo("AUTHENTICATION_FAILED");

        ResponseEntity<String> login = postJson("/login",
                body("email", email, "password", "Password123!"), null, null);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode loginTokens = objectMapper.readTree(login.getBody());
        String accessToken = loginTokens.get("accessToken").asText();
        String refreshToken = loginTokens.get("refreshToken").asText();

        ResponseEntity<String> withoutToken = getWithToken("/me", null);
        assertThat(withoutToken.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(withoutToken.getHeaders().getFirst("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(getWithToken("/me", "not-a-jwt").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<String> me = getWithToken("/me", accessToken);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(me.getBody()).get("email").asText()).isEqualTo(email);

        ResponseEntity<String> refreshed = postJson("/refresh", body("refreshToken", refreshToken), null, null);
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode refreshedTokens = objectMapper.readTree(refreshed.getBody());
        String newRefreshToken = refreshedTokens.get("refreshToken").asText();
        String newAccessToken = refreshedTokens.get("accessToken").asText();
        assertThat(newRefreshToken).isNotEqualTo(refreshToken);
        assertThat(getWithToken("/me", newAccessToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        RefreshClaims oldClaims = jwtService.parseRefreshToken(refreshToken);
        RefreshClaims newClaims = jwtService.parseRefreshToken(newRefreshToken);
        assertThat(redisTemplate.hasKey("auth:refresh:" + oldClaims.jti())).isFalse();
        assertThat(redisTemplate.hasKey("auth:refresh:" + newClaims.jti())).isTrue();

        ResponseEntity<String> reuseOld = postJson("/refresh", body("refreshToken", refreshToken), null, null);
        assertThat(reuseOld.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(objectMapper.readTree(reuseOld.getBody()).get("code").asText()).isEqualTo("INVALID_TOKEN");

        ResponseEntity<String> logoutWithoutAuth = postJson("/logout", body("refreshToken", newRefreshToken), null,
                null);
        assertThat(logoutWithoutAuth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<String> logout = postJson("/logout", body("refreshToken", newRefreshToken), newAccessToken,
                null);
        assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(redisTemplate.hasKey("auth:refresh:" + newClaims.jti())).isFalse();

        ResponseEntity<String> refreshAfterLogout = postJson("/refresh", body("refreshToken", newRefreshToken), null,
                null);
        assertThat(refreshAfterLogout.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(objectMapper.readTree(refreshAfterLogout.getBody()).get("code").asText()).isEqualTo("INVALID_TOKEN");

        ResponseEntity<String> secondLogout = postJson("/logout", body("refreshToken", newRefreshToken),
                newAccessToken, null);
        assertThat(secondLogout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** Проверяет конфликт дублирующего email и наличие записей аудита по действиям аутентификации. */
    @Test
    void duplicateRegistrationAndAuditTrail() throws Exception {
        String email = "audit-" + UUID.randomUUID() + "@example.com";
        JsonNode tokens = registerUser(email, "Password123!");
        String accessToken = tokens.get("accessToken").asText();

        ResponseEntity<String> duplicate = restTemplate.postForEntity("/register",
                new ru.example.payment_service_practice.auth.dto.RegisterRequest(email, "Password123!"),
                String.class);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(objectMapper.readTree(duplicate.getBody()).get("code").asText()).isEqualTo("EMAIL_ALREADY_EXISTS");

        postJson("/login", body("email", email, "password", "WrongPassword"), null, null);
        JsonNode me = objectMapper.readTree(getWithToken("/me", accessToken).getBody());
        String userId = me.get("id").asText();

        List<AuditLog> registerLogs = auditLogRepository.findByActionOrderByCreatedAtAsc("REGISTER");
        assertThat(registerLogs).anySatisfy(entry -> {
            assertThat(entry.getUserId()).isEqualTo(UUID.fromString(userId));
            assertThat(entry.getEntityId()).isEqualTo(userId);
        });
        List<AuditLog> failedLoginLogs = auditLogRepository.findByActionOrderByCreatedAtAsc("LOGIN_FAILED");
        assertThat(failedLoginLogs).anySatisfy(entry -> assertThat(entry.getDetails()).contains(email));
        List<AuditLog> failedRegisterLogs = auditLogRepository.findByActionOrderByCreatedAtAsc("REGISTER_FAILED");
        assertThat(failedRegisterLogs).anySatisfy(entry -> assertThat(entry.getDetails()).contains(email));
    }

    /** Проверяет отказ на пароль длиннее 72 байт UTF-8 (даже если символов меньше 72) и на 73 ASCII-символа. */
    @Test
    void rejectsPasswordExceedingBcryptByteLimit() throws Exception {
        String cyrillicPassword = "П".repeat(40); // 40 символов, но 80 байт в UTF-8
        ResponseEntity<String> multibyte = postJson("/register",
                body("email", "bytes-" + UUID.randomUUID() + "@example.com", "password", cyrillicPassword), null, null);
        assertThat(multibyte.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(multibyte.getBody()).get("code").asText()).isEqualTo("INVALID_REQUEST");

        ResponseEntity<String> tooLong = postJson("/register",
                body("email", "long-" + UUID.randomUUID() + "@example.com", "password", "a".repeat(73)), null, null);
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(tooLong.getBody()).get("code").asText()).isEqualTo("VALIDATION_ERROR");

        ResponseEntity<String> loginTooLong = postJson("/login",
                body("email", "bytes-" + UUID.randomUUID() + "@example.com", "password", cyrillicPassword), null, null);
        assertThat(loginTooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(objectMapper.readTree(loginTooLong.getBody()).get("code").asText()).isEqualTo("INVALID_REQUEST");
    }

    /** Проверяет, что при двух одновременных refresh с одним токеном успешен ровно один, а второй получает 401. */
    @Test
    void concurrentRefreshAllowsOnlyOneSuccessor() throws Exception {
        String email = "refresh-race-" + UUID.randomUUID() + "@example.com";
        String refreshToken = registerUser(email, "Password123!").get("refreshToken").asText();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<String>>> futures = List.of(
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/refresh", body("refreshToken", refreshToken), null, null);
                    }),
                    executor.submit(() -> {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return postJson("/refresh", body("refreshToken", refreshToken), null, null);
                    }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            ResponseEntity<String> first = futures.get(0).get(20, TimeUnit.SECONDS);
            ResponseEntity<String> second = futures.get(1).get(20, TimeUnit.SECONDS);
            List<Integer> statuses = List.of(first.getStatusCode().value(), second.getStatusCode().value());
            assertThat(statuses).containsExactlyInAnyOrder(200, 401);

            ResponseEntity<String> winner = first.getStatusCode().is2xxSuccessful() ? first : second;
            ResponseEntity<String> loser = first.getStatusCode().is2xxSuccessful() ? second : first;
            assertThat(objectMapper.readTree(loser.getBody()).get("code").asText()).isEqualTo("INVALID_TOKEN");

            String newRefreshToken = objectMapper.readTree(winner.getBody()).get("refreshToken").asText();
            RefreshClaims oldClaims = jwtService.parseRefreshToken(refreshToken);
            RefreshClaims newClaims = jwtService.parseRefreshToken(newRefreshToken);
            assertThat(redisTemplate.hasKey("auth:refresh:" + oldClaims.jti())).isFalse();
            assertThat(redisTemplate.hasKey("auth:refresh:" + newClaims.jti())).isTrue();

            ResponseEntity<String> nextRefresh = postJson("/refresh", body("refreshToken", newRefreshToken), null,
                    null);
            assertThat(nextRefresh.getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            executor.shutdownNow();
        }
    }
}
