package ru.example.payment_service_practice.auth;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ru.example.payment_service_practice.audit.AuditAction;
import ru.example.payment_service_practice.audit.AuditService;
import ru.example.payment_service_practice.auth.dto.LoginRequest;
import ru.example.payment_service_practice.auth.dto.MeResponse;
import ru.example.payment_service_practice.auth.dto.RefreshRequest;
import ru.example.payment_service_practice.auth.dto.RegisterRequest;
import ru.example.payment_service_practice.auth.dto.TokenResponse;
import ru.example.payment_service_practice.common.exception.AuthenticationFailedException;
import ru.example.payment_service_practice.common.exception.DuplicateEmailException;
import ru.example.payment_service_practice.common.exception.InvalidRequestException;
import ru.example.payment_service_practice.common.exception.InvalidTokenException;
import ru.example.payment_service_practice.common.exception.ResourceNotFoundException;
import ru.example.payment_service_practice.config.AppProperties;
import ru.example.payment_service_practice.security.AuthenticatedUser;
import ru.example.payment_service_practice.security.IssuedRefreshToken;
import ru.example.payment_service_practice.security.JwtService;
import ru.example.payment_service_practice.security.RefreshClaims;
import ru.example.payment_service_practice.security.RefreshTokenStore;

/**
 * Сервис аутентификации: регистрация, вход, ротация refresh-токенов, выход и профиль пользователя.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String ROLE_USER = "ROLE_USER";
    private static final String ENTITY_USER = "USER";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RefreshTokenStore refreshTokenStore;
    private final AuditService auditService;
    private final AppProperties properties;
    private final Clock clock;
    private final String dummyPasswordHash;

    /** Создаёт сервис аутентификации и заранее считает BCrypt-хеш для выравнивания времени неуспешного входа. */
    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService,
            RefreshTokenStore refreshTokenStore, AuditService auditService, AppProperties properties, Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.refreshTokenStore = refreshTokenStore;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
        this.dummyPasswordHash = passwordEncoder.encode("timing-equalization-dummy-password");
    }

    /**
     * Регистрирует пользователя с BCrypt-хешем пароля и сразу выдаёт пару токенов.
     * Аудит регистрации пишется в REQUIRES_NEW и сохраняется при откате.
     */
    @Transactional
    public TokenResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.email());
        ensurePasswordWithinBcryptLimit(request.password());
        if (userRepository.existsByEmail(email)) {
            auditService.log(null, AuditAction.REGISTER_FAILED, ENTITY_USER, null, Map.of("email", email));
            throw new DuplicateEmailException("Пользователь с таким email уже существует");
        }
        User user = new User(email, passwordEncoder.encode(request.password()), ROLE_USER, Instant.now(clock));
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            auditService.log(null, AuditAction.REGISTER_FAILED, ENTITY_USER, null, Map.of("email", email));
            throw new DuplicateEmailException("Пользователь с таким email уже существует");
        }
        auditService.log(user.getId(), AuditAction.REGISTER, ENTITY_USER, user.getId().toString(),
                Map.of("email", email));
        log.info("Зарегистрирован пользователь {}", user.getId());
        return issueTokens(user);
    }

    /**
     * Проверяет email и пароль, пишет аудит успеха/неудачи и выдаёт пару токенов.
     */
    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        ensurePasswordWithinBcryptLimit(request.password());
        Optional<User> userOpt = userRepository.findByEmail(email);
        boolean passwordMatches = userOpt
                .map(user -> passwordEncoder.matches(request.password(), user.getPasswordHash()))
                .orElseGet(() -> {
                    passwordEncoder.matches(request.password(), dummyPasswordHash);
                    return false;
                });
        if (userOpt.isEmpty() || !passwordMatches || !userOpt.get().isEnabled()) {
            auditService.log(null, AuditAction.LOGIN_FAILED, ENTITY_USER, null, Map.of("email", email));
            throw new AuthenticationFailedException("Неверный email или пароль");
        }
        User user = userOpt.get();
        auditService.log(user.getId(), AuditAction.LOGIN_SUCCESS, ENTITY_USER, user.getId().toString(),
                Map.of("email", email));
        return issueTokens(user);
    }

    /**
     * Ротирует refresh-токен безопасно: сначала проверяет пользователя и сохраняет новый jti,
     * затем атомарно погашает старый jti (compare-and-delete). При гонке двух refresh или logout
     * проигравший запрос удаляет свой новый токен и получает 401, а старый токен не теряется при сбое до ротации.
     */
    @Transactional(readOnly = true)
    public TokenResponse refresh(RefreshRequest request) {
        try {
            RefreshClaims claims = jwtService.parseRefreshToken(request.refreshToken());
            User user = userRepository.findById(claims.userId())
                    .filter(User::isEnabled)
                    .orElseThrow(() -> new InvalidTokenException("Владелец refresh-токена не найден или отключён"));
            String accessToken = jwtService.createAccessToken(user.getId(), user.getEmail(), user.getRole());
            IssuedRefreshToken newRefresh = jwtService.createRefreshToken(user.getId());
            Duration refreshTtl = properties.getJwt().getRefreshTtl();
            refreshTokenStore.store(newRefresh.jti(), user.getId(), refreshTtl);
            if (!refreshTokenStore.consumeOwned(claims.jti(), user.getId())) {
                refreshTokenStore.delete(newRefresh.jti());
                throw new InvalidTokenException("Refresh-токен отозван или не найден");
            }
            auditService.log(user.getId(), AuditAction.TOKEN_REFRESHED, ENTITY_USER, user.getId().toString());
            return new TokenResponse(accessToken, newRefresh.token(), "Bearer",
                    properties.getJwt().getAccessTtl().toSeconds(), refreshTtl.toSeconds());
        } catch (InvalidTokenException ex) {
            auditService.log(null, AuditAction.TOKEN_REFRESH_FAILED, ENTITY_USER, null,
                    Map.of("reason", ex.getMessage()));
            throw ex;
        }
    }

    /**
     * Инвалидирует refresh-токен текущего пользователя в Redis.
     * Выход идемпотентен: невалидный или уже отозванный токен не приводит к ошибке.
     * Почему так: access-JWT не хранится на сервере и живёт до 15 минут, поэтому logout отзывает refresh;
     * при гонке с refresh побеждает первый изменивший Redis, а для полного отзыва сессии нужен отдельный sid.
     */
    public void logout(AuthenticatedUser principal, String refreshToken) {
        String jti = null;
        boolean revoked = false;
        try {
            RefreshClaims claims = jwtService.parseRefreshToken(refreshToken);
            jti = claims.jti();
            if (claims.userId().equals(principal.id())) {
                revoked = refreshTokenStore.deleteIfOwned(claims.jti(), principal.id());
            }
        } catch (InvalidTokenException ex) {
            log.debug("Logout с недействительным refresh-токеном: {}", ex.getMessage());
        }
        auditService.log(principal.id(), AuditAction.LOGOUT, ENTITY_USER, principal.id().toString(),
                Map.of("jti", jti == null ? "unknown" : jti, "revoked", revoked));
    }

    /** Возвращает профиль пользователя по id из access-токена. */
    @Transactional(readOnly = true)
    public MeResponse me(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Пользователь не найден"));
        return new MeResponse(user.getId(), user.getEmail(), user.getRole(), user.getCreatedAt());
    }

    /** Выпускает access- и refresh-токены, сохраняя refresh jti в Redis с TTL 7 дней. */
    private TokenResponse issueTokens(User user) {
        String accessToken = jwtService.createAccessToken(user.getId(), user.getEmail(), user.getRole());
        IssuedRefreshToken refreshToken = jwtService.createRefreshToken(user.getId());
        Duration refreshTtl = properties.getJwt().getRefreshTtl();
        refreshTokenStore.store(refreshToken.jti(), user.getId(), refreshTtl);
        return new TokenResponse(accessToken, refreshToken.token(), "Bearer",
                properties.getJwt().getAccessTtl().toSeconds(), refreshTtl.toSeconds());
    }

    /** Проверяет, что пароль в UTF-8 не превышает лимит BCrypt в 72 байта (а не только 72 символа). */
    private void ensurePasswordWithinBcryptLimit(String password) {
        if (password != null && password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidRequestException("Пароль не должен превышать 72 байта в кодировке UTF-8");
        }
    }

    /** Нормализует email: обрезает пробелы и приводит к нижнему регистру. */
    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
