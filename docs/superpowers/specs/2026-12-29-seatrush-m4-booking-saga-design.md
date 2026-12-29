# M4 design: booking saga, mock payment, compensation, dead-letter topics

- Date: 2026-12-29
- Status: Approved by the user on 2026-12-29 (decisions 020-024)
- Builds on `2026-11-24-seatrush-design.md`. Where they differ, this document wins for M4.

## Intent
Turn a held seat into a sold seat, so SeatRush sells tickets instead of only reserving them. It must stay small enough for the owner to explain every line in an interview.

**Goals**
- A seat is never sold twice, even if messages repeat, arrive late or a service crashes.
- A buyer who doesn't get the seat is never charged.
- Every order ends in a final state, or sits in a visible place for a person to handle.

**Non-goals:** real payments, prices or amounts, notification-service, waiting room, reconciler, chaos scripts, Grafana, load-test comparison (M5/M6).

**Failure even if it works:** the owner can't explain it, or a doc claims something that wasn't tested.

## Terms
- **Saga:** a chain of local transactions across services, with an undo action for steps that can be undone.
- **Orchestrator:** the service that stores the saga's state and decides the next step (booking-service).
- **Pivot:** the step after which we only retry forward (seat marked SOLD).
- **Authorize / capture:** reserve the money / take it.
- **Dead-letter topic (DLT):** a side topic for messages that keep failing.
- **Idempotent:** doing it twice has the same effect as once.

## Approaches
- **Payment order** (decision 020): refund if late / freeze the hold / refuse late charges and refund / **authorize, sell, capture (chosen)**.
- **Communication** (decision 021): all Kafka / all HTTP after `SeatHeld` / **HTTP to payment, Kafka to inventory (chosen)**.

## Flow
```mermaid
sequenceDiagram
    participant I as inventory-service
    participant K as Kafka
    participant B as booking-service
    participant P as payment-service
    I->>K: SeatHeld (now with expiresAt)
    K->>B: save order as AUTHORIZING
    B->>P: authorize (worker, HTTP)
    B->>K: ConfirmSeat
    K->>I: does this order still hold the seat?
    alt yes
        I->>K: SeatSold
        K->>B: CAPTURING
        B->>P: capture
        Note over B: CONFIRMED
    else no
        I->>K: SeatRejected
        K->>B: CANCELLING
        B->>P: cancel the authorization
        Note over B: CANCELLED
    end
```

## Order states (booking-service)
| State | Who moves it on | Next |
|---|---|---|
| AUTHORIZING | worker calls authorize | authorized → CONFIRMING + `ConfirmSeat`; declined → DECLINED + `ReleaseSeat`; hold deadline passed → CANCELLING |
| CONFIRMING | reply from inventory | `SeatSold` → CAPTURING; `SeatRejected` → CANCELLING |
| CAPTURING | worker calls capture | captured → CONFIRMED; refused by payment, or 10 failed attempts → CAPTURE_FAILED |
| CANCELLING | worker calls cancel | cancelled → CANCELLED; errors are retried without a limit |
| CONFIRMED, DECLINED, CANCELLED | nobody (final) | |
| CAPTURE_FAILED | a person | seat stays SOLD |

Every move is a conditional update: `UPDATE ... SET status = <new> WHERE order_ref = ? AND status = <old>`. If it changes 0 rows, the message was a duplicate or came late, and is ignored. A move and the command it sends are saved in one transaction (outbox).

CONFIRMING has no timeout. The seat may already be SOLD, so cancelling on a guess could give away a seat for free. The command is safe in Kafka, so a reply comes once inventory is up.

## Parts

### payment-service (new, port 8083)
- `POST /api/payments/{orderRef}/authorize`, `/capture`, `/cancel`. Each returns the payment's status: AUTHORIZED, DECLINED, CAPTURED or CANCELLED.
- `orderRef` in the path is the idempotency key: repeating a call returns the stored result.
- Cancelling a payment that doesn't exist stores CANCELLED, which blocks an authorization that arrives later.
- Capturing anything not authorized, or cancelling a captured payment, returns 409.
- Settings: `latency-ms` and `decline-rate`.
- State is in memory. Shortcut: a restart forgets all payments.

### booking-service (new, port 8082, database `seatrush_booking`)
- **Consumer** of `seat-events`: saves the order or applies a reply. No HTTP calls here.
- **Worker** (`@Scheduled`): takes due orders with `FOR UPDATE SKIP LOCKED` and moves their `next_attempt_at` 10s ahead as a lease (a temporary claim). It commits, and only then calls payment in parallel on virtual threads. No database transaction is open during a call. If the worker dies, the lease runs out and the order is picked up again.
- HTTP timeout 3s, shorter than the lease. Failed calls are retried after 1s, doubling up to 30s.
- **API:** `GET /api/bookings/{orderRef}` with `X-User-Id`. Returns the state; 404 if unknown or another user's. It can be 404 for about a second after a hold, until `SeatHeld` arrives.
- Tables: `booking_order`, `outbox`.

### inventory-service (changes)
- `SeatHeld` gains `expiresAt`. `seat` gains `sold_order_ref` (NULL = not sold).
- **On `ConfirmSeat`:**
  1. MySQL already has this seat sold to this order: do nothing (duplicate).
  2. New `confirm.lua`: if this order still holds the seat, remove the expiry so it never frees. If not, reply `SeatRejected`.
  3. In one transaction: `UPDATE seat SET sold_order_ref = ? WHERE id = ? AND event_id = ? AND sold_order_ref IS NULL` and write `SeatSold` to the outbox. This is the **final guard**: if Redis lost its data and the seat is already sold to someone else, 0 rows change and the reply is `SeatRejected`.
     Known gap: the losing order's Redis entry then stays and counts towards that user's limit. It needs Redis data loss first; the M6 reconciler can clean it up.
- **On `ReleaseSeat`:** run the existing `release.lua`.
- **Sold seats count towards the 4-seat limit.** `confirm.lua` gives them an infinite expiry in the user's sorted set. `claim.lua` must stop setting an expiry on that set once it contains a sold seat, otherwise the limit would reset.
- `release.lua` refuses to free a sold seat.
- Stats gain a `sold` count.

### common
- **Events:** `SeatHeld`, `SeatSold`, `SeatRejected` on `seat-events`; `ConfirmSeat`, `ReleaseSeat` on the new `seat-commands`. Both use key `eventId` and the `eventType` header.
- Remove `PaymentSucceeded`, `PaymentFailed`, `SeatReleased` and `BookingConfirmed`: nothing would send or read them. notification-service can bring `BookingConfirmed` back.
- **Outbox:** move the entity, repository and relay here, with the topic as a setting, so both services share one copy.

### Failed messages
- Retry in place, with a growing delay, for about a minute, then send to `seat-events-dlt` or `seat-commands-dlt`. A short MySQL outage should not send good messages there.
- Messages that can't be read (bad JSON, unknown type, missing field) go to the DLT at once.
- Nothing reads the DLTs automatically. A person inspects and replays them.

## What can go wrong
| Case | Result |
|---|---|
| Message delivered twice | Second one changes 0 rows or finds the seat already sold |
| Authorize reply lost | Same call repeated; payment returns the stored result |
| Hold expires during payment | `SeatRejected` → authorization cancelled |
| booking-service dies mid-saga | State is in MySQL; the lease runs out and work continues |
| inventory dies after Redis, before MySQL | Kafka redelivers; both steps are safe to repeat |
| Payment declined | Seat freed at once instead of after 5 minutes |
| `ConfirmSeat` ends in the DLT | Order stays CONFIRMING until someone replays it |
| payment-service restarts | Payments forgotten; a sold order ends in CAPTURE_FAILED |

## Tests
- **payment:** repeat calls, cancel before authorize, 409 cases.
- **inventory:** confirm sells; expired hold rejected; duplicate confirm; seat already sold in MySQL but missing in Redis; sold seats still count after another claim and after the TTL; release can't free a sold seat.
- **booking:** each state move; duplicate and late messages; lost reply; past deadline never authorizes; lease recovery; two workers.
- **Dead-letter:** an unreadable message reaches the DLT and the next message is still processed.
- **Whole stack (Compose, also in CI):** a hold becomes CONFIRMED; with declines on, the seat can be held again.

## Setup changes
- New library: `spring-boot-starter-restclient` (Spring's HTTP client) in booking-service. Its version comes from the Spring Boot 4.2.0 BOM.
- Compose, CI and the MySQL init script gain the two services and the new database. An existing MySQL volume needs `docker compose down -v`, which deletes local data; ask first.

## Calls made here (approved)
1. **No `processed_events` table**, although the spec and `qa.md` mention one. The order's primary key and conditional updates already remove duplicates.
2. **A failed capture is parked as CAPTURE_FAILED in the table, not in a DLT** as decision 020 says. It is an HTTP call, so there is no Kafka message to park. Logged as decision 023.
3. **Shared outbox code in `common`** instead of a copy. It already had two bugs fixed (010, 015); the price is that both services depend on the same code.
4. **No `BookingConfirmed` event yet**, because nothing would read it.
5. **In-memory payment state.**

## Left to the builder
Class names, exact batch and poll settings, and task order.
