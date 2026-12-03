# Architecture

## Built now: baseline-service (Approach A)

One Spring Boot app. A purchase is one MySQL transaction (READ COMMITTED) that serializes on row locks.

```mermaid
sequenceDiagram
    participant C as Client
    participant API as PurchaseController
    participant S as PurchaseService
    participant DB as MySQL (InnoDB)
    C->>API: POST .../seats/{seatId}/purchase<br/>X-User-Id, Idempotency-Key
    API->>S: purchase(eventId, seatId, userId, key)
    S->>DB: BEGIN
    S->>DB: SELECT purchase WHERE key (stored result?)
    alt key already used
        S-->>API: same request: stored result / different request: 422
    else new key
        S->>DB: upsert + SELECT user_event_quota ... FOR UPDATE (lock 1)
        S->>DB: SELECT seat ... FOR UPDATE (lock 2)
        S->>DB: UPDATE seat SOLD, quota +1 (if allowed)
        S->>DB: INSERT purchase(key, outcome)
        S->>DB: COMMIT (releases locks)
        S-->>API: Sold / Taken / LimitExceeded
    end
    API-->>C: 200 / 409 / 404 / 400 / 422 / 503
```

### Components
- **PurchaseController**: HTTP mapping; required headers; maps the sealed `PurchaseResult` to status codes.
- **PurchaseService**: the transaction. Lock order is always quota row, then seat row (prevents deadlocks). Duplicate-key race on the same Idempotency-Key → returns the winner's stored result.
- **QuotaRepository**: plain SQL for the per-user lock row (decision 009).
- **ApiErrors**: exception → status mapping, including 503 when Hikari can't provide a connection within 2s.
- **Flyway** `V1__init.sql`: tables `seat`, `purchase`, `user_event_quota`.

### Data
| Table | Purpose |
|---|---|
| `seat` | one row per seat; `status` AVAILABLE/SOLD, `owner_user_id` |
| `purchase` | one row per Idempotency-Key: request details + outcome (also used to detect oversells) |
| `user_event_quota` | one lockable row per (user, event): seats bought, max 4 |

### Known bottleneck
Buyers of the same seat (or the same user) wait on a row lock while holding a DB connection (pool of 20). This is the cost the planned Redis design avoids. Measurements: not done yet (Task 4).

## Planned (not built)
Waiting room → Redis atomic claim → Kafka saga (booking, payment) → MySQL conditional update as final guard. See `docs/superpowers/specs/2026-11-24-seatrush-design.md`.
