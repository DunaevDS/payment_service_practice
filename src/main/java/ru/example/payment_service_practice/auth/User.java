package ru.example.payment_service_practice.auth;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Пользователь сервиса: email, BCrypt-хеш пароля, роль и признак активности.
 */
@Entity
@Table(name = "users")
public class User {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(nullable = false, length = 50)
    private String role;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Конструктор для JPA. */
    protected User() {
    }

    /** Создаёт нового активного пользователя с заданными учётными данными. */
    public User(String email, String passwordHash, String role, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
        this.enabled = true;
        this.createdAt = createdAt;
    }

    /** Возвращает идентификатор пользователя. */
    public UUID getId() {
        return id;
    }

    /** Возвращает нормализованный email пользователя. */
    public String getEmail() {
        return email;
    }

    /** Возвращает BCrypt-хеш пароля. */
    public String getPasswordHash() {
        return passwordHash;
    }

    /** Возвращает роль пользователя в формате Spring Security. */
    public String getRole() {
        return role;
    }

    /** Возвращает признак активности учётной записи. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Возвращает время регистрации пользователя. */
    public Instant getCreatedAt() {
        return createdAt;
    }
}
