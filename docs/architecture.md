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

## Approach B: the booking saga

Three services turn a held seat into a sale. booking-service is the orchestrator: it stores each order's state and decides the next step.

```mermaid
sequenceDiagram
    participant C as Client
    participant I as inventory-service
    participant K as Kafka
    participant B as booking-service
    participant P as payment-service (mock)
    C->>I: POST hold
    I->>K: SeatHeld (outbox)
    K->>B: save order: AUTHORIZING
    B->>P: authorize (HTTP, from a worker)
    alt declined
        B->>K: ReleaseSeat
        K->>I: free the seat
    else authorized
        B->>K: ConfirmSeat (outbox): CONFIRMING
        K->>I: still held by this order?
        alt yes: seat SOLD (the pivot)
            I->>K: SeatSold
            K->>B: CAPTURING
            B->>P: capture: CONFIRMED
        else no
            I->>K: SeatRejected
            K->>B: CANCELLING
            B->>P: cancel: CANCELLED
        end
    end
    C->>B: GET /api/bookings/{orderRef}
```

Before the seat is sold, a failure is undone. After it, the only step left is taking the money, which is retried and never undone (decision 020). If it keeps failing, the order is parked as CAPTURE_FAILED (decision 023).

## waiting-room-service

Port 8084, Redis only. It lets buyers into the sale in arrival order, at a set rate (decisions 025-028, 030).

```mermaid
sequenceDiagram
    participant C as Buyer
    participant W as waiting-room-service
    participant R as Redis
    participant I as inventory-service
    C->>W: join
    W->>R: queue.lua: next number, or the one you have
    W-->>C: WAITING, your place
    loop every 2s
        C->>W: status
        W->>R: queue.lua: move "now serving" forward, compare
    end
    W-->>C: ADMITTED + signed token (5 minutes)
    C->>I: hold + X-Admission-Token
    Note over I: check the token (no Redis, no MySQL),<br/>then the user's request limit
    I-->>C: 200 / 403 without a valid token
```

- **WaitingRoom / queue.lua**: a place is your number minus "now serving". Each request moves "now serving" forward by the time passed, using Redis's clock. Unused turns are not saved up.
- **QueueController**: the API. At most 500 requests per IP address in 10 seconds.
- **`admission` module**: the signed token and the rate limiter, shared with inventory-service.

| Redis key | Purpose |
|---|---|
| `queue:{eventId}` | last number given out, now serving, last update; expires 24h after last use |
| `ticket:{eventId}:{userId}` | the buyer's number; expires 5 minutes after their turn is due (bug 026) |
| `rate:{name}:{who}` | requests in the current 10 seconds (also used by inventory-service) |

## inventory-service

Redis decides who holds a seat. MySQL makes the final decision on a sale, and Kafka announces both. It has its own database, `seatrush_inventory` (database-per-service).

```mermaid
flowchart LR
    C[Client] -->|POST hold| API[HoldController / HoldService]
    API -->|0. taken by someone else?| R
    API -->|1. key already used?| DB[(MySQL<br/>hold + outbox)]
    API -->|2. claim.lua, atomic| R[(Redis<br/>seats, holds with TTL)]
    API -->|3. winner only:<br/>hold + outbox row, one transaction| DB
    API -.->|save never started or key clash:<br/>release.lua| R
    Relay[OutboxRelay<br/>polls every 1s] -->|4. unsent rows| DB
    Relay -->|5. SeatHeld, key = eventId| K[[Kafka<br/>seat-events]]
```

### Components
- **HoldController**: checks the input (400), the admission token (403), then the limit of 10 requests per user and event in 10 seconds (429). A buyer without a token never reaches Redis or MySQL.
- **HoldService**: seat already taken? (Redis) → idempotency lookup → Redis claim → save. Losing buyers never reach MySQL (bug 021). It frees the seat only if the save certainly didn't happen; otherwise the 5-minute TTL does (decisions 013, 018).
- **RedisInventory**: runs `claim.lua` / `release.lua`. One script checks the seat, checks the 4-seat limit and sets the hold, so nothing can run in between.
- **Reconciler**: every 30s, compares Redis with MySQL and corrects Redis. It frees seats held for over 60s that MySQL never recorded (decision 029), then restores missing sales, live holds and, last, the seat list with `restore.lua` (decision 032). A seat can't be claimed until it is listed, so nobody can take a sold seat during the repair. Which lists are incomplete is decided before the holds are read, so this also holds if Redis is emptied in the middle of a run (bug 027).
- **HoldStore**: writes the hold and its outbox row in one MySQL transaction.
- **SeatCommandListener / SeatSaleService**: on `ConfirmSeat`, checks for a repeat in MySQL, runs `confirm.lua` (removes the hold's expiry), then sells the seat with a conditional update. That update is the final guard: it works only if nobody has bought the seat. On `ReleaseSeat`, ends the hold in MySQL, then frees it in Redis (bug 016).
- **OutboxRelay** (in `common`, shared with booking-service, decision 022): sends unsent rows to Kafka, at-least-once (decision 015). Repeats while batches are full, and puts the event type in an `eventType` header (decision 019). Uses READ COMMITTED and one 2s deadline per batch, so a slow Kafka doesn't block new holds (bug 010).

### Data
| Store | Key or table | Purpose |
|---|---|---|
| Redis | `seats:{eventId}` | set of seats that exist |
| Redis | `hold:{eventId}:{seatId}` | who holds the seat; expires after 5 minutes, or never once sold |
| Redis | `user:{eventId}:{userId}` | the user's live holds and sold seats, for the limit |
| MySQL | `seat`, `hold`, `outbox` | seats and who bought them (`sold_order_ref`), durable holds, events waiting for Kafka |

## booking-service

Port 8082, database `seatrush_booking`.

- **SeatEventListener**: creates orders and applies replies. It makes no HTTP calls, because one slow call would hold up the whole concert's messages (decision 021).
- **OrderStore**: every status change is `UPDATE ... WHERE status = <expected>`, so repeated and late messages do nothing (decision 024). A change and its command are saved in one transaction.
- **PaymentWorker**: takes up to 50 due orders with a 10s lease, commits, then calls payment-service in parallel. Repeats while batches are full (bug 019), on its own scheduler thread so it can't delay the outbox relay (bug 018). Failed calls are retried after 1s, doubling up to 30s.
- **BookingController**: `GET /api/bookings/{orderRef}` for the buyer.

| Table | Purpose |
|---|---|
| `booking_order` | one row per order: its status, hold deadline, and when to try next |
| `outbox` | commands waiting for Kafka |

## payment-service

Port 8083. A mock card gateway with authorize, capture and cancel. The order number is the idempotency key. Payments are kept in memory. Delay and decline rate can be set.

## Metrics

inventory-service and booking-service publish `/actuator/prometheus` (decision 033). Only that page and `health` are open.

| Metric | Meaning |
|---|---|
| `seatrush_drift_found` | differences the last finished reconciler run found, by kind |
| `seatrush_drift_repaired_total` | repairs since the start, by kind |
| `seatrush_reconciler_run_seconds_count` | finished runs; if it stops rising, `drift_found` is out of date |
| `seatrush_outbox_unsent` | messages waiting for Kafka |
| `seatrush_dead_letters_total` | messages sent to a dead-letter topic, by original topic |
| `seatrush_orders` | unfinished and CAPTURE_FAILED orders, by status |
| `http_server_requests_seconds` | built in: count and time of requests |

### Dashboard

```mermaid
flowchart LR
    I[inventory-service] -->|metrics page| P[(Prometheus :9090)]
    B[booking-service] -->|metrics page| P
    P -->|queries| G[Grafana :3000]
```

Prometheus fetches both pages every 5s and keeps the history; Grafana draws it. Both start only with `--profile monitoring`. The data source and the dashboard are files in `docker/`, so a new clone shows the same charts. Viewing needs no login, and nobody can log in to edit.

Read "Drift found" together with "Reconciler runs finished": if no runs finish, the drift number is old.

## Kafka topics

| Topic | From, to | Messages |
|---|---|---|
| `seat-events` | inventory to booking | `SeatHeld`, `SeatSold`, `SeatRejected` |
| `seat-commands` | booking to inventory | `ConfirmSeat`, `ReleaseSeat` |
| `seat-events-dlt`, `seat-commands-dlt` | dead-letter topics | messages that still failed after retries (about 60s in booking, 5 minutes in inventory), or that can't be read |

All use `eventId` as the key, so one concert's messages stay in order.
