package ru.example.payment_service_practice.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import ru.example.payment_service_practice.common.exception.InvalidTokenException;
import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.security.AccessTokenClaims;
import ru.example.payment_service_practice.security.IssuedRefreshToken;
import ru.example.payment_service_practice.security.JwtService;
import ru.example.payment_service_practice.security.RefreshClaims;

/**
 * Unit-тесты JwtService: выпуск и проверка access/refresh токенов с фиксированными часами.
 */
class JwtServiceTest {

    private static final String SECRET = "test-secret-key-for-jwt-hs256-0123456789abcdef";
    private static final String ISSUER = "test-issuer";
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    /** Создаёт настройки JWT с заданным секретом, issuer и TTL. */
    private AppProperties properties(String secret) {
        AppProperties properties = new AppProperties();
        properties.getJwt().setSecret(secret);
        properties.getJwt().setIssuer(ISSUER);
        properties.getJwt().setAccessTtl(Duration.parse("PT15M"));
        properties.getJwt().setRefreshTtl(Duration.parse("P7D"));
        return properties;
    }

    /** Создаёт сервис JWT с фиксированными часами на момент NOW. */
    private JwtService serviceAt(Instant instant) {
        return new JwtService(properties(SECRET), Clock.fixed(instant, ZoneOffset.UTC));
    }

    /** Проверяет, что выпуск и разбор access-токена возвращает userId, email, role, jti и expiresAt. */
    @Test
    void issuesAndParsesAccessTokenClaims() {
        JwtService jwtService = serviceAt(NOW);
        UUID userId = UUID.randomUUID();

        String token = jwtService.createAccessToken(userId, "user@example.com", "USER");
        AccessTokenClaims claims = jwtService.parseAccessToken(token);

        assertThat(claims.userId()).isEqualTo(userId);
        assertThat(claims.email()).isEqualTo("user@example.com");
        assertThat(claims.role()).isEqualTo("USER");
        assertThat(claims.jti()).isNotBlank();
        assertThat(claims.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    /** Проверяет, что refresh-токен содержит jti, userId и срок действия примерно 7 дней. */
    @Test
    void issuesRefreshTokenWithSevenDayExpiry() {
        JwtService jwtService = serviceAt(NOW);
        UUID userId = UUID.randomUUID();

        IssuedRefreshToken issued = jwtService.createRefreshToken(userId);
        RefreshClaims claims = jwtService.parseRefreshToken(issued.token());

        assertThat(issued.token()).isNotBlank();
        assertThat(issued.jti()).isNotBlank();
        assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
        assertThat(claims.userId()).isEqualTo(userId);
        assertThat(claims.jti()).isEqualTo(issued.jti());
        assertThat(claims.expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
    }

    /** Проверяет, что access-токен нельзя разобрать как refresh-токен. */
    @Test
    void rejectsAccessTokenWhenParsedAsRefresh() {
        JwtService jwtService = serviceAt(NOW);
        String accessToken = jwtService.createAccessToken(UUID.randomUUID(), "user@example.com", "USER");

        assertThatThrownBy(() -> jwtService.parseRefreshToken(accessToken))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("тип");
    }

    /** Проверяет, что refresh-токен нельзя разобрать как access-токен. */
    @Test
    void rejectsRefreshTokenWhenParsedAsAccess() {
        JwtService jwtService = serviceAt(NOW);
        String refreshToken = jwtService.createRefreshToken(UUID.randomUUID()).token();

        assertThatThrownBy(() -> jwtService.parseAccessToken(refreshToken))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("тип");
    }

    /** Проверяет, что просроченный access-токен отклоняется при переводе часов вперёд. */
    @Test
    void rejectsExpiredAccessToken() {
        JwtService issuerService = serviceAt(NOW);
        String token = issuerService.createAccessToken(UUID.randomUUID(), "user@example.com", "USER");
        JwtService laterService = serviceAt(NOW.plus(Duration.ofMinutes(16)));

        assertThatThrownBy(() -> laterService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("истёк");
    }

    /** Проверяет, что просроченный refresh-токен отклоняется после истечения 7 дней. */
    @Test
    void rejectsExpiredRefreshToken() {
        JwtService issuerService = serviceAt(NOW);
        String token = issuerService.createRefreshToken(UUID.randomUUID()).token();
        JwtService laterService = serviceAt(NOW.plus(Duration.ofDays(8)));

        assertThatThrownBy(() -> laterService.parseRefreshToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("истёк");
    }

    /** Проверяет, что токен с подделанной подписью отклоняется. */
    @Test
    void rejectsTokenWithTamperedSignature() {
        JwtService jwtService = serviceAt(NOW);
        String token = jwtService.createAccessToken(UUID.randomUUID(), "user@example.com", "USER");
        String[] parts = token.split("\\.");
        String signature = parts[2];
        // Меняем первый символ подписи: он несёт значащие биты и гарантированно меняет декодированные байты.
        char first = signature.charAt(0);
        char replacement = first == 'A' ? 'B' : 'A';
        String tampered = parts[0] + "." + parts[1] + "." + replacement + signature.substring(1);

        assertThatThrownBy(() -> jwtService.parseAccessToken(tampered))
                .isInstanceOf(InvalidTokenException.class);
    }

    /** Проверяет, что мусорная строка и пустой токен отклоняются. */
    @Test
    void rejectsGarbageAndBlankTokens() {
        JwtService jwtService = serviceAt(NOW);

        assertThatThrownBy(() -> jwtService.parseAccessToken("not-a-jwt"))
                .isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> jwtService.parseAccessToken(""))
                .isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> jwtService.parseAccessToken(null))
                .isInstanceOf(InvalidTokenException.class);
    }

    /** Проверяет, что токен с другим issuer отклоняется. */
    @Test
    void rejectsTokenIssuedByAnotherIssuer() {
        String token = serviceAt(NOW).createAccessToken(UUID.randomUUID(), "user@example.com", "USER");
        AppProperties otherProperties = properties(SECRET);
        otherProperties.getJwt().setIssuer("other-issuer");
        JwtService otherService = new JwtService(otherProperties, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> otherService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("issuer");
    }

    /** Проверяет, что конструктор с коротким секретом (меньше 32 байт) бросает IllegalStateException. */
    @Test
    void rejectsShortSecretInConstructor() {
        AppProperties shortSecret = properties("0123456789012345678901234567890");

        assertThatThrownBy(() -> new JwtService(shortSecret, Clock.fixed(NOW, ZoneOffset.UTC)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    /** Проверяет, что конструктор с null-секретом бросает IllegalStateException. */
    @Test
    void rejectsNullSecretInConstructor() {
        AppProperties nullSecret = properties(null);

        assertThatThrownBy(() -> new JwtService(nullSecret, Clock.fixed(NOW, ZoneOffset.UTC)))
                .isInstanceOf(IllegalStateException.class);
    }
}
