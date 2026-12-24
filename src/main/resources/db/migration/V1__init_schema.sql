-- Схема ведётся Flyway, Hibernate работает в режиме validate.
-- Почему так: PostgreSQL нужен для ON CONFLICT (идемпотентность), FOR UPDATE SKIP LOCKED (outbox/settlement),
-- UUID, NUMERIC(19,4) для денег и TIMESTAMPTZ для времени; версионируемая миграция фиксирует схему явно.

-- Пользователи сервиса аутентификации.
CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(50) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_users_email UNIQUE (email)
);

-- Платежи и их состояние (state machine).
CREATE TABLE payments (
    id UUID PRIMARY KEY,
    amount NUMERIC(19, 4) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(32) NOT NULL,
    description VARCHAR(255),
    created_by UUID NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    authorized_at TIMESTAMPTZ,
    captured_at TIMESTAMPTZ,
    settled_at TIMESTAMPTZ,
    refunded_at TIMESTAMPTZ,
    CONSTRAINT fk_payments_user FOREIGN KEY (created_by) REFERENCES users (id)
);

CREATE INDEX idx_payments_status_captured_at ON payments (status, captured_at);
CREATE INDEX idx_payments_created_by ON payments (created_by);

-- Сохранённые ответы для идемпотентных операций. UNIQUE-ограничение на Idempotency-Key.
CREATE TABLE idempotency_keys (
    id BIGSERIAL PRIMARY KEY,
    idempotency_key UUID NOT NULL,
    operation VARCHAR(64) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    response_status INTEGER,
    response_body TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_keys_key UNIQUE (idempotency_key)
);

-- Transactional Outbox: события пишутся в той же транзакции, что и платёж.
CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    -- Монотонный номер для строгого порядка событий одного платежа.
    seq BIGSERIAL NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    topic VARCHAR(128) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT
);

CREATE INDEX idx_outbox_events_pending ON outbox_events (published_at, seq);
CREATE INDEX idx_outbox_events_aggregate_seq ON outbox_events (aggregate_id, seq);
CREATE UNIQUE INDEX uq_outbox_events_seq ON outbox_events (seq);

-- Аудит действий пользователей и платежей.
CREATE TABLE audit_logs (
    id BIGSERIAL PRIMARY KEY,
    user_id UUID,
    action VARCHAR(64) NOT NULL,
    entity_type VARCHAR(64) NOT NULL,
    entity_id VARCHAR(128),
    details TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_logs_user_created_at ON audit_logs (user_id, created_at);
CREATE INDEX idx_audit_logs_action ON audit_logs (action);
