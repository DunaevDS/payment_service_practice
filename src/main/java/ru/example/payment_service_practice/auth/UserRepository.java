package ru.example.payment_service_practice.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Репозиторий пользователей.
 */
public interface UserRepository extends JpaRepository<User, UUID> {

    /** Ищет пользователя по нормализованному email. */
    Optional<User> findByEmail(String email);

    /** Проверяет существование пользователя с указанным email. */
    boolean existsByEmail(String email);
}
