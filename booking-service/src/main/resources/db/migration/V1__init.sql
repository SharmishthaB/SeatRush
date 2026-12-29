-- One row per purchase attempt: the saga's saved state. IDs compare exactly, like in Java and Redis (bug 014).
CREATE TABLE booking_order (
    order_ref       VARCHAR(36)  PRIMARY KEY,
    event_id        VARCHAR(36)  NOT NULL,
    seat_id         VARCHAR(36)  NOT NULL,
    user_id         VARCHAR(64)  NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    hold_expires_at TIMESTAMP(3) NOT NULL,
    attempts        INT          NOT NULL DEFAULT 0, -- payment calls tried in the current status
    next_attempt_at TIMESTAMP(3) NOT NULL,           -- the payment worker leaves the order alone until then
    created_at      TIMESTAMP(3) NOT NULL,
    INDEX idx_order_due (status, next_attempt_at)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

-- Transactional outbox: commands for inventory-service, saved in the same transaction as the status change.
CREATE TABLE outbox (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    aggregate_id VARCHAR(36)  NOT NULL, -- eventId, used as the Kafka key
    event_type   VARCHAR(32)  NOT NULL,
    payload      JSON         NOT NULL,
    created_at   TIMESTAMP(3) NOT NULL,
    sent_at      TIMESTAMP(3) NULL,
    INDEX idx_outbox_unsent (sent_at, id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
