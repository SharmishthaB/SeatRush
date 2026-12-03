CREATE TABLE seat (
    id            VARCHAR(36) PRIMARY KEY,
    event_id      VARCHAR(36) NOT NULL,
    label         VARCHAR(16) NOT NULL,
    status        ENUM('AVAILABLE', 'SOLD') NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    INDEX idx_seat_event (event_id)
);

-- One row per Idempotency-Key: the stored result of that request.
CREATE TABLE purchase (
    idempotency_key VARCHAR(64) PRIMARY KEY,
    user_id         VARCHAR(64) NOT NULL,
    event_id        VARCHAR(36) NOT NULL,
    seat_id         VARCHAR(36) NOT NULL,
    outcome         VARCHAR(16) NOT NULL,
    created_at      TIMESTAMP   NOT NULL,
    INDEX idx_purchase_event (event_id)
);

-- The row every purchase by one user for one event locks first (decision 009).
CREATE TABLE user_event_quota (
    user_id      VARCHAR(64) NOT NULL,
    event_id     VARCHAR(36) NOT NULL,
    seats_bought INT         NOT NULL,
    PRIMARY KEY (user_id, event_id)
);
