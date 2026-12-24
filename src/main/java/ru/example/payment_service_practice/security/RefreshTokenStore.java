package ru.example.payment_service_practice.security;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Хранилище refresh-токенов в Redis: ключ по jti, значение — id владельца, TTL ограничивает срок жизни.
 * Почему так: Redis даёт TTL и атомарные операции; Lua compare-and-delete не позволяет удалить чужой токен
 * и разрешает гонку logout/refresh. Новый jti сохраняется до погашения старого, чтобы сбой не оставил клиента без refresh.
 */
@Component
public class RefreshTokenStore {

    private static final String KEY_PREFIX = "auth:refresh:";
    /** Атомарно удаляет ключ только при совпадении значения-владельца (compare-and-delete). */
    private static final DefaultRedisScript<Long> DELETE_IF_OWNED_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /** Создаёт хранилище поверх StringRedisTemplate. */
    public RefreshTokenStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** Сохраняет refresh-токен в Redis с заданным TTL. */
    public void store(String jti, UUID userId, Duration ttl) {
        redisTemplate.opsForValue().set(key(jti), userId.toString(), ttl);
    }

    /**
     * Атомарно извлекает и удаляет refresh-токен, только если он принадлежит указанному пользователю.
     * Возвращает false, если токен уже отозван, истёк или принадлежит другому пользователю.
     */
    public boolean consumeOwned(String jti, UUID userId) {
        Long deleted = redisTemplate.execute(DELETE_IF_OWNED_SCRIPT, List.of(key(jti)), userId.toString());
        return deleted != null && deleted == 1L;
    }

    /** Удаляет refresh-токен по jti без проверки владельца (используется для отката только что созданного токена). */
    public void delete(String jti) {
        redisTemplate.delete(key(jti));
    }

    /** Атомарно удаляет refresh-токен только если он принадлежит указанному пользователю. */
    public boolean deleteIfOwned(String jti, UUID userId) {
        return consumeOwned(jti, userId);
    }

    /** Строит полный ключ Redis для jti. */
    private String key(String jti) {
        return KEY_PREFIX + jti;
    }
}
