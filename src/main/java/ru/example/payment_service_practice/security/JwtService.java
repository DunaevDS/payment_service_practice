package ru.example.payment_service_practice.security;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import ru.example.payment_service_practice.common.exception.InvalidTokenException;
import ru.example.payment_service_practice.config.AppProperties;

/**
 * Сервис выпуска и проверки JWT (HS256): access-токен 15 минут и refresh-токен 7 дней.
 * Почему так: короткий stateless access-JWT снижает цену утечки и не требует серверной сессии;
 * refresh-JWT с уникальным jti хранится в Redis, чтобы токен можно было отозвать при logout и ротации.
 * HS256 достаточен для одного сервиса с общим секретом; секрет обязателен и проверяется на длину ≥ 32 байт.
 */
@Service
public class JwtService {

    private static final String CLAIM_TYPE = "type";
    private static final String TYPE_ACCESS = "access";
    private static final String TYPE_REFRESH = "refresh";
    private static final int MIN_SECRET_BYTES = 32;

    private final byte[] secret;
    private final String issuer;
    private final Duration accessTtl;
    private final Duration refreshTtl;
    private final Clock clock;

    /** Создаёт сервис JWT и проверяет достаточную длину секрета для HS256. */
    public JwtService(AppProperties properties, Clock clock) {
        AppProperties.Jwt jwt = properties.getJwt();
        if (jwt.getSecret() == null || jwt.getSecret().getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET должен быть задан и содержать не менее 32 байт для HS256");
        }
        this.secret = jwt.getSecret().getBytes(StandardCharsets.UTF_8);
        this.issuer = jwt.getIssuer();
        this.accessTtl = jwt.getAccessTtl();
        this.refreshTtl = jwt.getRefreshTtl();
        this.clock = clock;
    }

    /** Выпускает подписанный access-токен с claims пользователя. */
    public String createAccessToken(UUID userId, String email, String role) {
        Instant now = Instant.now(clock);
        JWTClaimsSet claims = baseClaims(userId, now, now.plus(accessTtl), TYPE_ACCESS)
                .claim("email", email)
                .claim("role", role)
                .build();
        return sign(claims);
    }

    /** Выпускает подписанный refresh-токен с уникальным jti для хранения в Redis. */
    public IssuedRefreshToken createRefreshToken(UUID userId) {
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plus(refreshTtl);
        String jti = UUID.randomUUID().toString();
        JWTClaimsSet claims = baseClaims(userId, now, expiresAt, TYPE_REFRESH)
                .jwtID(jti)
                .build();
        return new IssuedRefreshToken(sign(claims), jti, expiresAt);
    }

    /** Проверяет подпись, тип и срок access-токена и возвращает его claims. */
    public AccessTokenClaims parseAccessToken(String token) {
        JWTClaimsSet claims = parseAndValidate(token, TYPE_ACCESS);
        return new AccessTokenClaims(
                parseUserId(claims.getSubject()),
                claims.getClaim("email") instanceof String email ? email : null,
                claims.getClaim("role") instanceof String role ? role : null,
                claims.getJWTID(),
                claims.getExpirationTime().toInstant());
    }

    /** Проверяет подпись, тип и срок refresh-токена и возвращает владельца и jti. */
    public RefreshClaims parseRefreshToken(String token) {
        JWTClaimsSet claims = parseAndValidate(token, TYPE_REFRESH);
        if (claims.getJWTID() == null || claims.getJWTID().isBlank()) {
            throw new InvalidTokenException("Refresh-токен не содержит jti");
        }
        return new RefreshClaims(parseUserId(claims.getSubject()), claims.getJWTID(),
                claims.getExpirationTime().toInstant());
    }

    /** Создаёт базовый builder claims с issuer, subject, типом и сроками. */
    private JWTClaimsSet.Builder baseClaims(UUID userId, Instant issuedAt, Instant expiresAt, String type) {
        return new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(userId.toString())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .jwtID(UUID.randomUUID().toString())
                .claim(CLAIM_TYPE, type);
    }

    /** Подписывает claims алгоритмом HS256 и сериализует в компактный JWT. */
    private String sign(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(), claims);
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Не удалось подписать JWT", ex);
        }
    }

    /** Разбирает и проверяет подпись, issuer, тип и срок действия JWT. */
    private JWTClaimsSet parseAndValidate(String token, String expectedType) {
        if (token == null || token.isBlank()) {
            throw new InvalidTokenException("Токен отсутствует");
        }
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(token);
            if (!jwt.verify(new MACVerifier(secret))) {
                throw new InvalidTokenException("Неверная подпись токена");
            }
        } catch (java.text.ParseException | JOSEException ex) {
            throw new InvalidTokenException("Некорректный токен", ex);
        }
        try {
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!issuer.equals(claims.getIssuer())) {
                throw new InvalidTokenException("Неверный issuer токена");
            }
            if (!expectedType.equals(claims.getStringClaim(CLAIM_TYPE))) {
                throw new InvalidTokenException("Неверный тип токена");
            }
            Date expiration = claims.getExpirationTime();
            if (expiration == null || !expiration.toInstant().isAfter(Instant.now(clock))) {
                throw new InvalidTokenException("Срок действия токена истёк");
            }
            return claims;
        } catch (java.text.ParseException ex) {
            throw new InvalidTokenException("Некорректные claims токена", ex);
        }
    }

    /** Преобразует subject JWT в UUID, отклоняя некорректное значение. */
    private UUID parseUserId(String subject) {
        if (subject == null) {
            throw new InvalidTokenException("Токен не содержит subject");
        }
        try {
            return UUID.fromString(subject);
        } catch (IllegalArgumentException ex) {
            throw new InvalidTokenException("Некорректный subject токена", ex);
        }
    }
}
