# Architecture

## baseline-service (Approach A)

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
Buyers of the same seat (or the same user) wait on a row lock while holding a DB connection (pool of 20). The inventory-service below moves that contention to Redis. Measurements: `docs/metrics.md`.

## inventory-service (Approach B, step 1)

Redis decides who gets the seat. MySQL records the winners, and Kafka announces them. It has its own database, `seatrush_inventory` (database-per-service).

```mermaid
flowchart LR
    C[Client] -->|POST hold| API[HoldController / HoldService]
    API -->|1. key already used?| DB[(MySQL<br/>hold + outbox)]
    API -->|2. claim.lua, atomic| R[(Redis<br/>seats, holds with TTL)]
    API -->|3. winner only:<br/>hold + outbox row, one transaction| DB
    API -.->|save never started or key clash:<br/>release.lua| R
    Relay[OutboxRelay<br/>polls every 1s] -->|4. unsent rows| DB
    Relay -->|5. SeatHeld, key = eventId| K[[Kafka<br/>seat-events]]
```

### Components
- **HoldService**: idempotency lookup → Redis claim → save. It frees the seat only if the save certainly didn't happen; otherwise the 5-minute TTL does (decisions 013, 018).
- **RedisInventory**: runs `claim.lua` / `release.lua`. One script checks the seat, checks the 4-seat limit and sets the hold, so nothing can run in between.
- **HoldStore**: writes the hold and its outbox row in one MySQL transaction.
- **OutboxRelay**: sends unsent rows to Kafka, at-least-once (decision 015). Repeats while batches are full, and puts the event type in an `eventType` header (decision 019). Uses READ COMMITTED and one 2s deadline per batch, so a slow Kafka doesn't block new holds (bug 010).

### Data
| Store | Key or table | Purpose |
|---|---|---|
| Redis | `seats:{eventId}` | set of seats that exist |
| Redis | `hold:{eventId}:{seatId}` | who holds the seat; expires after 5 minutes |
| Redis | `user:{eventId}:{userId}` | the user's live holds, for the limit |
| MySQL | `seat`, `hold`, `outbox` | seats, durable holds, events waiting for Kafka |

## Planned (not built)
Waiting room → (Redis claim, built) → Kafka saga (booking, payment) → MySQL conditional update as final guard. See `docs/superpowers/specs/2026-11-24-seatrush-design.md`.
