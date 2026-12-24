-- Seats that exist (Redis gets the same ids in seats:{eventId} when seeded).
CREATE TABLE seat (
    id       VARCHAR(36) PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL,
    label    VARCHAR(16) NOT NULL,
    INDEX idx_seat_event (event_id)
);

-- Durable record of each hold; order_ref is derived from (user, Idempotency-Key).
CREATE TABLE hold (
    order_ref       VARCHAR(36) PRIMARY KEY,
    idempotency_key VARCHAR(64) NOT NULL,
    user_id         VARCHAR(64) NOT NULL,
    event_id        VARCHAR(36) NOT NULL,
    seat_id         VARCHAR(36) NOT NULL,
    created_at      TIMESTAMP(3) NOT NULL,
    expires_at      TIMESTAMP(3) NOT NULL,
    UNIQUE KEY uk_hold_idempotency_key (idempotency_key),
    INDEX idx_hold_event_seat (event_id, seat_id)
);

-- Transactional outbox: written in the same transaction as the hold, relayed to Kafka later.
CREATE TABLE outbox (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    aggregate_id VARCHAR(36) NOT NULL, -- eventId, used as the Kafka key
    event_type   VARCHAR(32) NOT NULL,
    payload      JSON        NOT NULL,
    created_at   TIMESTAMP(3) NOT NULL,
    sent_at      TIMESTAMP(3) NULL,
    INDEX idx_outbox_unsent (sent_at, id)
);
