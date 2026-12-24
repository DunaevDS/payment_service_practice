# Payment Service с идемпотентностью

MVP сервис платежей на **Java 21 + Spring Boot 3.5.16**: REST API, идемпотентность по `Idempotency-Key`, явная state machine, банковское округление, Transactional Outbox + Kafka, JWT-аутентификация с refresh-токенами в Redis, аудит через `REQUIRES_NEW`, метрики/структурные логи/трассировка, тесты на Testcontainers и запуск всего стека одной командой.

## Архитектура

```mermaid
flowchart LR
    Client["Клиент / curl / тест"] -->|HTTP + JWT| API["Spring MVC REST API"]

    subgraph SVC["payment-service (Spring Boot)"]
        SEC["Security Filter Chain<br/>JWT access validation"] --> API
        API --> AUTH["AuthService"]
        API --> PAY["PaymentService"]
        PAY --> IDEM["IdempotencyService<br/>idempotency_keys"]
        PAY --> STATE["PaymentStateMachine / Payment"]
        PAY --> OUTBOX_W["OutboxService"]
        PAY --> AUDIT["AuditService<br/>REQUIRES_NEW"]
        AUTH --> AUDIT
        SETTLE["SettlementService<br/>scheduled"] --> OUTBOX_W
        SETTLE --> AUDIT
        OUTBOX_P["OutboxPublisher<br/>scheduled"] --> KAFKA_T["KafkaTemplate"]
        METRICS["PaymentMetrics / Micrometer"] -.-> PAY
        METRICS -.-> OUTBOX_P
        LOGS["Logstash JSON logs<br/>MDC traceId/spanId/requestId"] -.-> API
    end

    AUTH --> REDIS["Redis<br/>refresh jti + TTL"]
    PAY --> PG["PostgreSQL<br/>payments, idempotency_keys,<br/>outbox_events, audit_logs, users"]
    OUTBOX_P --> PG
    OUTBOX_W --> PG
    AUDIT --> PG
    KAFKA_T --> KAFKA["Kafka<br/>payment-events"]
    METRICS --> PROM["Prometheus<br/>/actuator/prometheus"]
    SVC -.->|spans| ZIPKIN["Zipkin :9411"]
```

### Поток платежа

```mermaid
stateDiagram-v2
    [*] --> CREATED: POST /payments
    CREATED --> AUTHORIZED: POST /payments/{id}/authorize
    AUTHORIZED --> CAPTURED: POST /capture или /payments/{id}/capture
    CAPTURED --> SETTLED: SettlementService (фон)
    CAPTURED --> REFUNDED: POST /refund
    SETTLED --> REFUNDED: POST /refund
    REFUNDED --> [*]
```

Каждый переход выполняется в одной транзакции PostgreSQL и сопровождается записью в `outbox_events` и в `audit_logs` (аудит — в отдельной транзакции `REQUIRES_NEW`).

### Transactional Outbox

1. `PaymentService` меняет `payments` и в той же транзакции вызывает `OutboxService.append(...)` (`Propagation.MANDATORY`) → строка в `outbox_events`.
2. Транзакция коммитится атомарно: либо есть и платёж, и событие, либо нет ничего.
3. `OutboxPublisher` раз в `app.outbox.poll-interval-ms` забирает `published_at IS NULL ... FOR UPDATE SKIP LOCKED`, отправляет JSON в Kafka ключом `paymentId` и проставляет `published_at`.
4. При ошибке Kafka событие остаётся в outbox: `attempts += 1`, `last_error`, метрика `outbox_events_failed_total`; следующий запуск повторит отправку.

Гарантия доставки — **at-least-once**; потребители должны дедуплицировать по `eventId`.

## REST API

### Аутентификация

| Метод | Путь | Доступ | Описание |
|---|---|---|---|
| `POST` | `/register` | публичный | Регистрация (`email`, `password` 8–72) → `201` + пара токенов |
| `POST` | `/login` | публичный | Вход (`email`, `password`) → `200` + пара токенов |
| `POST` | `/refresh` | публичный | Ротация по `refreshToken` → новая пара; старый refresh отзывается |
| `GET` | `/me` | Bearer access | Профиль текущего пользователя |
| `POST` | `/logout` | Bearer access | Инвалидация `refreshToken` в Redis (идемпотентно) |

Ответ с токенами:

```json
{
  "accessToken": "<JWT HS256, 15 минут>",
  "refreshToken": "<JWT HS256, 7 дней>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "refreshExpiresIn": 604800
}
```

### Платежи

Для всех мутирующих эндпоинтов обязателен заголовок **`Idempotency-Key: <UUID>`** и `Authorization: Bearer <accessToken>`.

| Метод | Путь | Описание |
|---|---|---|
| `POST` | `/payments` | Создать платёж (`CREATED`). Тело: `amount`, `currency`, `description?` |
| `POST` | `/payments/{id}/authorize` | `CREATED → AUTHORIZED` |
| `POST` | `/capture` | `AUTHORIZED → CAPTURED`. Тело: `{"paymentId":"<uuid>"}` |
| `POST` | `/payments/{id}/capture` | То же по path-варианту, тело не требуется |
| `POST` | `/refund` | Полный возврат `CAPTURED/SETTLED → REFUNDED`. Тело: `{"paymentId":"<uuid>","reason?":"..."}` |
| `POST` | `/payments/{id}/refund` | То же по path-варианту, необязательное тело `{"reason?":"..."}` |
| `GET` | `/payments/{id}` | Текущее состояние платежа (только владелец) |

> `authorize` добавлен как отдельный шаг, чтобы state machine `CREATED → AUTHORIZED → CAPTURED → SETTLED` была полностью проходима через API. `SETTLED` выставляется фоновым `SettlementService` через `app.settlement.delay` (по умолчанию 30 секунд).

Пример полного сценария:

```bash
BASE=http://localhost:8080

# 1. Регистрация
TOKENS=$(curl -s -X POST $BASE/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.com","password":"Password123!"}')
ACCESS=$(echo "$TOKENS" | jq -r .accessToken)
REFRESH=$(echo "$TOKENS" | jq -r .refreshToken)

# 2. Создание платежа (идемпотентно)
PAYMENT=$(curl -s -X POST $BASE/payments \
  -H "Authorization: Bearer $ACCESS" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amount":10.015,"currency":"USD","description":"order #1"}')
ID=$(echo "$PAYMENT" | jq -r .id)
# amount в ответе = 10.02 (RoundingMode.HALF_EVEN)

# 3. Авторизация
curl -s -X POST $BASE/payments/$ID/authorize \
  -H "Authorization: Bearer $ACCESS" \
  -H "Idempotency-Key: $(uuidgen)"

# 4. Capture
curl -s -X POST $BASE/capture \
  -H "Authorization: Bearer $ACCESS" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"paymentId\":\"$ID\"}"

# 5. Подождать settlement (app.settlement.delay) и проверить статус
curl -s $BASE/payments/$ID -H "Authorization: Bearer $ACCESS"

# 6. Возврат
curl -s -X POST $BASE/refund \
  -H "Authorization: Bearer $ACCESS" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"paymentId\":\"$ID\",\"reason\":\"customer request\"}"

# 7. Refresh и logout
NEW=$(curl -s -X POST $BASE/refresh -H 'Content-Type: application/json' \
  -d "{\"refreshToken\":\"$REFRESH\"}")
NEW_ACCESS=$(echo "$NEW" | jq -r .accessToken)
NEW_REFRESH=$(echo "$NEW" | jq -r .refreshToken)
curl -s -o /dev/null -w '%{http_code}\n' -X POST $BASE/logout \
  -H "Authorization: Bearer $NEW_ACCESS" \
  -H 'Content-Type: application/json' \
  -d "{\"refreshToken\":\"$NEW_REFRESH\"}"
```

### Идемпотентность

- `Idempotency-Key` — обязательный UUID, уникальность обеспечивается `CONSTRAINT uq_idempotency_keys_key UNIQUE (idempotency_key)`.
- Захват ключа: `INSERT INTO idempotency_keys ... ON CONFLICT (idempotency_key) DO NOTHING` в одной транзакции с операцией.
- Повтор с тем же ключом и тем же запросом → возвращается сохранённый JSON-ответ и согласованный HTTP-статус (replay), новая запись/событие не создаются.
- Повтор с тем же ключом, но другим телом, операцией или пользователем → `409 IDEMPOTENCY_CONFLICT`.
- Если операция завершилась ошибкой (например, `409 INVALID_PAYMENT_STATE`), транзакция откатывает и ключ, и outbox — ключ можно переиспользовать после исправления запроса.
- Конкурентные запросы с одним ключом безопасны: PostgreSQL блокирует вставку до коммита первого, второй получает сохранённый ответ. Покрыто тестом с двумя потоками.

### Формат ошибок

```json
{
  "timestamp": "2026-12-24T10:15:30Z",
  "status": 409,
  "code": "INVALID_PAYMENT_STATE",
  "message": "Недопустимый переход состояния платежа: CREATED -> CAPTURED",
  "path": "/payments/.../capture",
  "traceId": "6b2cb8...",
  "fieldErrors": null
}
```

Коды: `VALIDATION_ERROR`, `MISSING_HEADER`, `INVALID_PARAMETER`, `INVALID_BODY`, `INVALID_REQUEST`, `NOT_FOUND`, `INVALID_PAYMENT_STATE`, `IDEMPOTENCY_CONFLICT`, `EMAIL_ALREADY_EXISTS`, `AUTHENTICATION_FAILED`, `INVALID_TOKEN`, `UNAUTHORIZED`, `FORBIDDEN`, `DATA_CONFLICT`, `INTERNAL_ERROR`.

## Деньги и округление

- `BigDecimal`, в БД `NUMERIC(19,4)`.
- `MoneyNormalizer`: масштаб по ISO 4217 (`Currency.getDefaultFractionDigits()`), округление `RoundingMode.HALF_EVEN`.
- Примеры: `1.005 USD → 1.00`, `1.015 USD → 1.02`, `1.025 USD → 1.02`, `2.5 JPY → 2`, `3.5 JPY → 4`, `1.2345 KWD → 1.234`.
- Неизвестная валюта, неположительная сумма после округления, превышение точности → `400`.

## Безопасность

- `BCryptPasswordEncoder` (сила по умолчанию 10), пароль никогда не возвращается и не логируется.
- Access JWT: HS256, 15 минут, claims `sub`/`email`/`role`/`type=access`/`jti`/`iss`/`iat`/`exp`.
- Refresh JWT: HS256, 7 дней, `type=refresh`, уникальный `jti`; в Redis ключ `auth:refresh:{jti} → userId` с TTL 7 дней.
- Ротация refresh при `/refresh` через атомарный `GETDEL`; повторное использование старого токена → `401`.
- `/logout` удаляет refresh текущего пользователя из Redis; access-токен живёт до истечения 15 минут (осознанный компромисс).
- Stateless: `SessionCreationPolicy.STATELESS`, CSRF отключён (нет cookie-сессий), JSON-ответы `401/403` вместо редиректов.
- Чужие платежи недоступны: возвращается `404` (не раскрываем существование).
- JWT-секрет проверяется на длину ≥ 32 байт при старте.
- Для неуспешного входа выполняется фиктивный BCrypt-`matches`, чтобы снизить утечку по времени.

## Аудит

- `AuditService.log(...)` — `@Transactional(propagation = REQUIRES_NEW)`; запись коммитится отдельно и переживает откат бизнес-транзакции.
- Таблица `audit_logs`: `user_id`, `action`, `entity_type`, `entity_id`, `details` (JSON), `created_at`.
- Действия: `REGISTER`, `REGISTER_FAILED`, `LOGIN_SUCCESS`, `LOGIN_FAILED`, `TOKEN_REFRESHED`, `TOKEN_REFRESH_FAILED`, `LOGOUT`, `PAYMENT_CREATED`, `PAYMENT_AUTHORIZED`, `PAYMENT_CAPTURED`, `PAYMENT_SETTLED`, `PAYMENT_REFUNDED`.

## Наблюдаемость

- **Метрики:** `/actuator/prometheus` (Prometheus), `/actuator/metrics`.
  - `payment_operations_total{operation,result}` — операции `create/authorize/capture/refund/settle`, результат `success/failure/replayed`.
  - `payment_operation_duration_seconds{operation,result}` — таймер длительности.
  - `payment_idempotency_replays_total{operation}` — воспроизведённые ответы.
  - `outbox_events_published_total{event_type}`, `outbox_events_failed_total{event_type}`.
  - стандартные метрики JVM, HTTP, HikariCP, Kafka, Redis.
- **Логи:** JSON в stdout (`logback-spring.xml`, Logstash encoder), поля `timestamp`, `level`, `message`, `logger_name`, `service`, `traceId`, `spanId`, `requestId`, `httpMethod`, `httpPath`, `durationMs`, `httpStatus`.
- **Трассировка:** Micrometer Tracing + Brave → Zipkin (`ZIPKIN_ENDPOINT`), UI на `http://localhost:9411`. `traceId` возвращается в теле ошибок API. Наблюдения `KafkaTemplate` включены (`spring.kafka.template.observation-enabled=true`), но outbox публикуется асинхронно: спан публикации начинается в планировщике, а с исходным HTTP-запросом его связывают `paymentId`/`eventId`, а не общий trace.
- **Health:** `/actuator/health` без деталей (PostgreSQL, Redis, диск, Ping); Kafka в стандартный health не входит — деградация публикации отслеживается метриками `outbox_events_failed_total` и `attempts`/`last_error` в `outbox_events`.

## Запуск

### Всё одной командой (Docker Compose)

Секрет JWT обязателен (fallback-значения в конфигурации нет — приложение не стартует без `JWT_SECRET` длиной ≥ 32 байт):

```bash
# Linux/macOS
JWT_SECRET="$(openssl rand -base64 48)" docker compose up --build

# Windows PowerShell
$env:JWT_SECRET = [Convert]::ToBase64String((1..48 | ForEach-Object { Get-Random -Maximum 256 }))
docker compose up --build
```

Поднимаются: `postgres:16-alpine`, `redis:7-alpine`, `kafka` (`apache/kafka:3.9.1`, KRaft, внешний listener `localhost:29092`), `zipkin`, `app` (сборка из `Dockerfile`).
Порты инфраструктуры и API опубликованы только на loopback (`127.0.0.1`).
После старта: API — `http://localhost:8080`, Zipkin — `http://localhost:9411`, Prometheus-метрики — `http://localhost:8080/actuator/prometheus`, health — `http://localhost:8080/actuator/health`.

Переменные для `app` можно переопределить: `JWT_SECRET` (обязателен), `APP_SETTLEMENT_DELAY` (например, `5s`).

### Локально без Docker для приложения

```bash
# 1. Поднять инфраструктуру
docker compose up -d postgres redis kafka zipkin

# 2. Запустить приложение (Java 21)
export DB_URL=jdbc:postgresql://localhost:5432/payments
export KAFKA_BOOTSTRAP_SERVERS=localhost:29092   # внешний listener Kafka
export JWT_SECRET=$(openssl rand -base64 48)
./mvnw spring-boot:run
```

Для запуска с хоста используется `localhost:29092` (внутри compose приложение ходит на `kafka:9092`).

### Переменные окружения

| Переменная | По умолчанию | Назначение |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/payments` | JDBC URL PostgreSQL |
| `DB_USERNAME` / `DB_PASSWORD` | `payments` / `payments` | Учётные данные БД |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis для refresh-токенов |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Bootstrap Kafka |
| `JWT_SECRET` | **обязателен** (≥32 байта) | HMAC-секрет JWT; без него приложение не стартует |
| `ZIPKIN_ENDPOINT` | `http://localhost:9411/api/v2/spans` | Экспорт трейсов |
| `APP_SETTLEMENT_DELAY` | `30s` (в YAML `PT30S`) | Задержка `CAPTURED → SETTLED` |
| `APP_OUTBOX_POLL_INTERVAL_MS` | `500` | Интервал опроса outbox |
| `SERVER_PORT` | `8080` | Порт API |

## Тесты

```bash
# все тесты (нужен запущенный Docker для Testcontainers)
./mvnw test

# только unit-тесты (без Docker)
./mvnw -Dtest='ru.example.payment_service_practice.unit.*Test' test

# только интеграционные и e2e
./mvnw -Dtest='*IntegrationTest,*E2ETest' test
```

Покрытие (65 тестов):

- **Unit (51):** `MoneyNormalizerTest` (15: HALF_EVEN, валюты, границы), `PaymentStateMachineTest` (5: матрица переходов), `PaymentEntityTest` (6: timestamps, запрет переходов), `JwtServiceTest` (11: claims, сроки, подпись, типы, короткий секрет), `OutboxPublisherTest` (6: успех/ошибка Kafka, продолжение батча после одиночной ошибки, остановка после трёх ошибок подряд, метрики), `IdempotencyServiceTest` (8: захват ключа, fingerprint, replay/conflict).
- **Интеграционные (Testcontainers: PostgreSQL + Kafka + Redis, 14):**
  - `PaymentE2ETest` (1) — e2e: регистрация → `/me` → создание → authorize → capture → SETTLED → refund, replay'и, конфликт ключа, порядок и состав событий Kafka, отсутствие pending outbox, метрики Prometheus и health.
  - `AuthIntegrationTest` (5) — BCrypt-хеш, TTL refresh в Redis, JWT 15 мин / 7 дней, login/me/refresh-ротация/повторное использование/logout, `WWW-Authenticate: Bearer`, лимит 72 байта UTF-8 для BCrypt, конкурентный refresh (ровно один успешный), аудит.
  - `PaymentIdempotencyIntegrationTest` (5) — гонка двух одновременных запросов с одним ключом, снимок ответа, конфликты ключа, откат idempotency/outbox при недопустимом переходе, изоляция чужих платежей, конкурентные refund'ы с разными ключами (200 + 409, одно событие), path-эндпоинты, валидация.
  - `OutboxAndAuditIntegrationTest` (3) — откат бизнес-транзакции откатывает outbox, но аудит `REQUIRES_NEW` остаётся; `lockPending` выдаёт только головное событие платежа; доставка события в Kafka и метрики.

## Компромиссы и ограничения

- **At-least-once, а не exactly-once.** Возможны дубли событий при потере ack Kafka; потребитель должен дедуплицировать по `eventId`.
- **Полный возврат.** Частичные refund'ы и статус `PARTIALLY_REFUNDED` не реализованы, чтобы не усложнять state machine; сумма возврата всегда равна сумме платежа.
- **Settlement по расписанию.** `SETTLED` выставляется фоновым процессом после задержки, а не внешним подтверждением провайдера; задержка настраивается.
- **Access-токен не отзывается при logout.** Он действует до 15 минут; отзывается refresh. Полный отзыв требует blacklist по `jti`.
- **Идемпотентные ключи и ответы, а также опубликованные события outbox хранятся бессрочно.** Нужна фоновая очистка/архивация: ключи и опубликованный outbox старше окна идемпотентности (например, 72 часов); pending-события общим TTL удалять нельзя.
- **Outbox без DLQ и backoff.** `lockPending` выдаёт только головное событие каждого платежа (`NOT EXISTS` по `seq`), поэтому порядок событий платежа сохраняется даже при нескольких publisher. Одиночная ошибка не блокирует остальные платежи (publisher продолжает батч), но серия из трёх ошибок подряд считается недоступностью Kafka и прерывает батч. Постоянно падающее событие будет повторяться и требовать внимания по `attempts`/`last_error`/`outbox_events_failed_total`; для продакшена нужен DLQ и backoff (`next_attempt_at`).
- **Outbox publisher держит транзакцию на время отправки в Kafka.** Время ограничено `max.block.ms=3s`, `request.timeout.ms=5s`, `delivery.timeout.ms=8s`, `app.outbox.send-timeout-ms=9s`; scheduler имеет пул из 4 потоков, чтобы публикация не блокировала settlement. Для больших нагрузок стоит вынести отправку за пределы транзакции (claim → send → mark).
- **Аудит в отдельной транзакции (fail-closed).** Ошибка аудита откатывает бизнес-операцию: платёж не проводится без записи в аудит. Возможна запись аудита попытки, которая затем откатилась на коммите (например, optimistic conflict), — для журнала попыток это приемлемо. `REQUIRES_NEW` берёт второе соединение из того же пула, поэтому `maximum-pool-size=20` при 10 одновременных запросах даёт запас; при росте нагрузки пул нужно увеличивать или выносить аудит в отдельный DataSource.
- **Мутации платежа сериализуются `SELECT ... FOR UPDATE`.** Конкурирующие capture/refund/settlement одного платежа выполняются последовательно: проигравший получает `409 INVALID_PAYMENT_STATE`, а не `500`; при редком optimistic-конфликте глобальный обработчик вернёт `409 CONCURRENT_MODIFICATION`.
- **Ротация refresh: новый токен сохраняется до погашения старого.** При гонке двух refresh успешен ровно один, проигравший удаляет свой новый токен. Если refresh и logout со старым `jti` идут одновременно, побеждает тот, кто первым изменит Redis: logout после успешной ротации старым токеном не отзовёт новый (для полного отзыва нужен стабильный идентификатор сессии).
- **Нет rate limiting на `/login` и `/register`.** BCrypt и запись аудита при неудачном входе расходуют CPU/БД; в продакшене лимиты ставятся на ingress (или в приложении) с ответом `429`.
- **Один инстанс Redis без кластера**, один брокер Kafka и одна партиция топика — рассчитано на демонстрационный/учебный масштаб. `FOR UPDATE SKIP LOCKED` в outbox и settlement позволяет горизонтально масштабировать приложение.
- **Actuator-эндпоинты открыты без JWT** для простоты скрейпинга, health не раскрывает детали (`show-details: never`); в продакшене их закрывают сетью или отдельным management-портом. Kafka не входит в `/actuator/health`; её деградация видна по метрикам outbox.
- **JWT в заголовке и в логах не логируется**; access/refresh токены не пишутся в логи и аудит.
- **Тесты используют общие контейнеры** PostgreSQL/Kafka/Redis на JVM; изоляция достигается уникальными email/платёжными ключами и фильтрацией событий по `paymentId`.

## Структура проекта

```
src/main/java/ru/example/payment_service_practice/
├── auth/          # User, AuthService, AuthController, DTO аутентификации
├── security/      # JwtService, фильтр, RefreshTokenStore (Redis), SecurityConfig
├── payment/       # Payment, PaymentStatus, PaymentStateMachine, сервисы, контроллер, метрики
├── idempotency/   # IdempotencyService (ON CONFLICT), сущность и репозиторий ключей
├── outbox/        # OutboxService, OutboxEvent, OutboxPublisher, PaymentEvent
├── audit/         # AuditService (REQUIRES_NEW), AuditLog, AuditAction
├── common/        # ApiError, GlobalExceptionHandler, RequestLoggingFilter, исключения
└── config/        # AppProperties, KafkaConfig, TimeConfig

src/main/resources/db/migration/V1__init_schema.sql
src/test/java/.../unit/         # unit-тесты
src/test/java/.../integration/  # Testcontainers-тесты и e2e
docker-compose.yml, Dockerfile
```

Причины выбора ключевых решений (PostgreSQL и Flyway, идемпотентность через `UNIQUE` + `ON CONFLICT`, `BigDecimal`/`HALF_EVEN`, явная state machine, Transactional Outbox, JWT + Redis, аудит `REQUIRES_NEW`, Micrometer/JSON-логи/Zipkin, Testcontainers) описаны в комментариях к соответствующим классам и методам.
