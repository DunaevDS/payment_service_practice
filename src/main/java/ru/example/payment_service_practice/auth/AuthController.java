package ru.example.payment_service_practice.auth;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import ru.example.payment_service_practice.auth.dto.LoginRequest;
import ru.example.payment_service_practice.auth.dto.LogoutRequest;
import ru.example.payment_service_practice.auth.dto.MeResponse;
import ru.example.payment_service_practice.auth.dto.RefreshRequest;
import ru.example.payment_service_practice.auth.dto.RegisterRequest;
import ru.example.payment_service_practice.auth.dto.TokenResponse;
import ru.example.payment_service_practice.security.AuthenticatedUser;

/**
 * REST-контроллер аутентификации: /register, /login, /me, /refresh, /logout.
 */
@RestController
public class AuthController {

    private final AuthService authService;

    /** Создаёт контроллер с сервисом аутентификации. */
    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** Регистрирует пользователя и возвращает пару JWT-токенов с кодом 201. */
    @PostMapping("/register")
    public ResponseEntity<TokenResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    /** Аутентифицирует пользователя по email и паролю и возвращает пару токенов. */
    @PostMapping("/login")
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    /** Обновляет пару токенов по действующему refresh-токену с ротацией. */
    @PostMapping("/refresh")
    public ResponseEntity<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return ResponseEntity.ok(authService.refresh(request));
    }

    /** Возвращает профиль текущего пользователя по access-токену. */
    @GetMapping("/me")
    public ResponseEntity<MeResponse> me(@AuthenticationPrincipal AuthenticatedUser principal) {
        return ResponseEntity.ok(authService.me(principal.id()));
    }

    /** Выполняет выход: инвалидирует refresh-токен в Redis. */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody LogoutRequest request) {
        authService.logout(principal, request.refreshToken());
        return ResponseEntity.noContent().build();
    }
}
