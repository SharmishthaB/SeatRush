# SeatRush M4: Booking Saga Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn a held seat into a sold seat with a mock payment, and undo the work safely when a step fails.

**Architecture:** booking-service stores each order's state. It calls payment-service over HTTP from a worker, and talks to inventory-service over Kafka through an outbox. Order: authorize → mark the seat SOLD (pivot) → capture.

**Tech Stack:** Java 25, Spring Boot 4.2.0, Spring for Apache Kafka 4.2.0, Spring Data JPA, Flyway, MySQL 8.4, Redis 7.4, Kafka 4.1.0, Testcontainers. New: `spring-boot-starter-restclient`.

**Spec:** `docs/superpowers/specs/2026-12-29-seatrush-m4-booking-saga-design.md`. Read it first; its state table and "What can go wrong" table are the source of truth. Decisions 020-024.

**Execution (chosen by the user):** native, meaning in the main session, task by task. The final whole-branch review runs the `/ponytail-audit` skill.

**Teaching approach:** one task at a time. Before each task, explain in plain language what it builds and why, define new terms once, then pause for questions.

## Global Constraints
- Packages: `dev.seatrush.payment` (port 8083), `dev.seatrush.booking` (port 8082, database `seatrush_booking`).
- Topics: `seat-events` (inventory → booking), `seat-commands` (booking → inventory), each with a `-dlt` topic. 3 partitions, 1 replica, key = `eventId`, `eventType` header.
- Hold 300s; 4 seats per user per event, **including sold seats**.
- Worker lease 10s; HTTP connect timeout 1s, read timeout 3s; retry after 1s, doubling, at most 30s; capture gives up after 10 attempts.
- Kafka retry: 1s, doubling, at most 10s apart, for 60s in total, then the DLT. Unreadable messages go there at once.
- No HTTP call in a Kafka consumer or inside a database transaction.
- `spring.threads.virtual.enabled=true`, `ddl-auto: validate`, `open-in-view: false`, Hikari 20 / 2000 ms, as in inventory-service.
- Secrets come from environment variables. IDs use the `utf8mb4_0900_bin` collation (bug 014).
- **Commit only when the user asks.** "Ask to commit" steps suggest a message. Never use `docs:` and never credit Claude.
- Devlog, `learnings.md` and `qa.md` are updated in the same turn as the event, not batched into Task 6.
- Run all commands from the repository root, with Docker Desktop running.

## Review Focus
1. A duplicate `ConfirmSeat` arrives after Redis lost its data → no `SeatRejected` for a seat this order already bought. (Task 3, `duplicateConfirmAfterRedisLossSendsNothing`)
2. A user buys 4 seats, then holds another after the hold time has passed → still refused. (Task 3, `soldSeatsCountAfterHoldTtl`)
3. An old `SeatHeld` without `expiresAt`, or broken JSON → goes to the DLT and doesn't block the next message. (Task 4, `unreadableMessageGoesToDltAndNextIsProcessed`)
4. MySQL fails briefly while a message is handled → it is retried, not sent to the DLT. (Task 4, `temporaryFailureIsRetriedNotDeadLettered`)
5. A buyer asks for someone else's order → 404, the same as an unknown one. (Task 4, `otherUsersOrderIs404`)

## Files
| Module | Files |
|---|---|
| `payment-service` | `PaymentApplication`, `PaymentController`, `Payments`, `PaymentStatus` |
| `common` | `events/` (records), `messaging/SeatEventReader`, `UnreadableMessageException`, `KafkaErrorConfig`, `outbox/OutboxEvent`, `OutboxRepository`, `OutboxRelay`, `Outbox` |
| `inventory-service` | new `SeatCommandListener`, `SeatSaleService`, `SaleStore`, `confirm.lua`, `V3__sold_seats.sql`; changes to `claim.lua`, `release.lua`, `RedisInventory`, `Seat`, `SeatRepository`, `SeedController`, `HoldStore` |
| `booking-service` | `BookingApplication`, `BookingOrder`, `OrderStatus`, `OrderRepository`, `OrderStore`, `SeatEventListener`, `BookingController`, `ApiErrors`, `PaymentClient`, `PaymentWorker`, `V1__init.sql` |

---

### Task 1: payment-service (mock)

**Explain first:** authorize vs capture; why the mock changes its state *before* it waits (so a client timeout produces a real "lost reply").

**Files:** create `payment-service/` (`pom.xml` with webmvc and starter-test, `Dockerfile`, `application.yml`, the classes above); add the module to `pom.xml`. Test: `payment-service/src/test/java/dev/seatrush/payment/PaymentsTest.java`, `PaymentApiIT.java`.

**Interfaces, produces:**
- `enum PaymentStatus { AUTHORIZED, DECLINED, CAPTURED, CANCELLED }`
- `POST /api/payments/{orderRef}/{authorize|capture|cancel}` → body `{"orderRef": "...", "status": "..."}`
- Settings `seatrush.payment.latency-ms` (default 100) and `seatrush.payment.decline-rate` (0.0 to 1.0, default 0; anything else fails at startup).

| Current state | authorize | capture | cancel |
|---|---|---|---|
| none | 200 AUTHORIZED or DECLINED | 409 | 200 CANCELLED (stored) |
| AUTHORIZED | 200 AUTHORIZED | 200 CAPTURED | 200 CANCELLED |
| DECLINED | 200 DECLINED | 409 | 200 DECLINED |
| CAPTURED | 409 | 200 CAPTURED | 409 |
| CANCELLED | 409 | 409 | 200 CANCELLED |

409 body: `{"error": "INVALID_STATE"}`. An `orderRef` that is blank or over 36 characters → 400.

- [x] **Step 1:** Create the branch: `git switch -c m4-booking-saga`.
- [x] **Step 2:** Write `PaymentsTest`: one parameterized test covering all 15 table cells, plus `parallelAuthorizeDecidesOnce` (decline rate 0.5, 100 parallel authorize calls for one order → all return the same status).
- [x] **Step 3:** Write `PaymentApiIT`: `authorizeThenCapture` (200, 200), `captureUnknownIs409`, `tooLongOrderRefIs400`.
- [x] **Step 4:** `.\mvnw.cmd -B -pl payment-service -am verify` → fails, classes missing.
- [x] **Step 5:** Implement. `Payments` keeps a `ConcurrentHashMap<String, PaymentStatus>` and changes it only inside `compute(...)`, which is atomic per key. The controller waits `latency-ms` after the change. Mark the map: `// shortcut: payments are lost on restart, use a database if the mock must survive one`.
- [x] **Step 6:** Same command → passes. Report the counts.
- [x] **Step 7:** Ask to commit: `feat: mock payment-service with authorize, capture and cancel`.

### Task 2: Shared messages, outbox and error handling in `common`

**Explain first:** command vs event; why the outbox moves; dead-letter topic; retrying in place vs skipping ahead.

**Files:** modify `common/pom.xml` (add `spring-boot-starter-data-jpa`, `spring-boot-starter-kafka`), the event records, `InventoryApplication`, `HoldStore`, inventory `application.yml`, `OutboxRelayIT`. Move the three outbox classes with `git mv`. Test: `common/src/test/java/dev/seatrush/common/messaging/SeatEventReaderTest.java` (add starter-test).

**Interfaces, produces:**
- `sealed interface SeatEvent` with `String eventId()`, permitting:
  - `SeatHeld(String eventId, String seatId, String orderRef, String userId, Instant at, Instant expiresAt)`
  - `SeatSold`, `SeatRejected`, `ConfirmSeat`, `ReleaseSeat`, each `(String eventId, String seatId, String orderRef, String userId, Instant at)`
  - Delete `PaymentSucceeded`, `PaymentFailed`, `SeatReleased`, `BookingConfirmed`.
- `SeatEvent SeatEventReader.read(ConsumerRecord<String, String> message)`; throws `UnreadableMessageException` for a missing or unknown `eventType`, bad JSON, or any null field.
- `void Outbox.add(SeatEvent event)`: saves a row in the caller's transaction (`@Transactional(propagation = MANDATORY)`, so calling it without one fails). `event_type` is the record's simple class name.
- `void OutboxRelay.relayAll()`, `int OutboxRelay.relayBatch()`, both public. Topic comes from `seatrush.outbox.topic`.
- `KafkaErrorConfig`: a `DefaultErrorHandler` bean using `DeadLetterPublishingRecoverer` (its default target is `<topic>-dlt`, same partition) and `ExponentialBackOff`. `UnreadableMessageException` is not retryable. Total retry time comes from `seatrush.kafka.retry-ms` (60000).

Each service's application class uses `scanBasePackages`, `@EntityScan` and `@EnableJpaRepositories` with its own package and `dev.seatrush.common`. Both `application.yml` files set `spring.kafka.consumer.auto-offset-reset: earliest`, so a new consumer doesn't skip waiting messages.

- [x] **Step 1:** Write `SeatEventReaderTest`: `readsEveryType` (round trip of all 5 records), `missingTypeIsUnreadable`, `unknownTypeIsUnreadable`, `badJsonIsUnreadable`, `heldWithoutExpiryIsUnreadable`.
- [x] **Step 2:** In `OutboxRelayIT.heldSeatEventReachesKafka`, also assert `event.expiresAt()` equals the `expiresAt` in the hold response.
- [x] **Step 3:** `.\mvnw.cmd -B -pl inventory-service -am verify` → fails to compile.
- [x] **Step 4:** Implement and move. Keep the comments for bugs 010 and 015. `HoldStore` calls `Outbox.add`.
- [x] **Step 5:** Same command → all earlier inventory tests (31) and the 5 new reader tests pass.
- [x] **Step 6:** Ask to commit: `refactor: share outbox and message handling through common`.

### Task 3: inventory-service sells seats

**Explain first:** the final guard; why Redis goes first and MySQL decides; why a sold seat must never expire.

**Files:** as in the table above. Test: `RedisInventoryIT` (extend), new `SeatSaleIT.java`.

**Interfaces:**
- Consumes: `SeatEventReader`, `Outbox.add`, `ConfirmSeat`, `ReleaseSeat`.
- Produces: `boolean RedisInventory.confirm(String eventId, String seatId, String userId, String orderRef)`; `void SeatSaleService.confirm(ConfirmSeat command)`; `void SaleStore.sell(ConfirmSeat command)` and `void SaleStore.reject(ConfirmSeat command)`; stats field `sold`.
- `SeatCommandListener`: topic `seat-commands`, group `inventory-service`. A message that isn't a command throws `UnreadableMessageException`.

`V3__sold_seats.sql`: `ALTER TABLE seat ADD COLUMN sold_order_ref VARCHAR(36) NULL;`

`confirm.lua` (KEYS: hold, user; ARGV: orderRef, seatId):
```lua
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
redis.call('PERSIST', KEYS[1])
redis.call('ZADD', KEYS[2], '+inf', ARGV[2])
redis.call('PERSIST', KEYS[2])
return 1
```
`claim.lua`: run the last `PEXPIRE` only if `ZCOUNT KEYS[3] +inf +inf` is 0.
`release.lua`: after the owner check, return 0 if `TTL KEYS[1]` is -1 (sold).

`SeatSaleService.confirm`: (1) seat already has this `sold_order_ref` in MySQL → return; (2) `RedisInventory.confirm` is false → `reject`; (3) otherwise `sell`.
`SaleStore.sell`, in one transaction: run the spec's conditional update. 1 row → add `SeatSold`. 0 rows → read the owner again: this order → add nothing; anyone else, or no such seat → add `SeatRejected`.

- [x] **Step 1:** Extend `RedisInventoryIT`:
  - `confirmRemovesExpiry`: hold key and user key both have TTL -1.
  - `confirmByOtherOrderIsRefused`: returns false and the TTL stays above 0.
  - `soldSeatsCountAfterHoldTtl`: hold and confirm 4 seats; a 5th claim at `now + 301s` → LIMIT_EXCEEDED.
  - `claimAfterSaleKeepsUserKey`: confirm 1 seat, claim another; the user key's TTL is still -1.
  - `releaseCannotFreeSoldSeat`: release after confirm; another user's claim → TAKEN.
- [x] **Step 2:** Write `SeatSaleIT`, calling `SeatSaleService` directly and reading the `outbox` table:
  - `confirmSellsSeat`: `sold_order_ref` set, one `SeatSold`, stats `sold` is 1.
  - `expiredHoldIsRejected`: delete the Redis hold key first → one `SeatRejected`, seat not sold.
  - `duplicateConfirmSendsNothing`: confirm twice → one `SeatSold` in total.
  - `duplicateConfirmAfterRedisLossSendsNothing`: confirm, delete the hold key, confirm again → no `SeatRejected`.
  - `seatSoldToSomeoneElseIsRejected`: set `sold_order_ref` to another order in MySQL while Redis says this order holds it → `SeatRejected`, owner unchanged.
  - `failedSaveCanBeRetried`: `SaleStore` spy throws once; the second call sells the seat.
  - `commandFromKafkaSellsSeat`: send `ConfirmSeat` to the real topic; within 10s the seat is sold.
  - `releaseCommandFreesSeat`: send `ReleaseSeat`; within 10s another user can hold the seat.
- [x] **Step 3:** `.\mvnw.cmd -B -pl inventory-service -am verify` → the new tests fail.
- [x] **Step 4:** Implement. Add `NewTopic` beans for `seat-commands` and `seat-commands-dlt`.
- [x] **Step 5:** Same command → passes. Then remove the `ZCOUNT` check, and separately step 1 of `confirm`; watch `claimAfterSaleKeepsUserKey` and `duplicateConfirmAfterRedisLossSendsNothing` fail, and restore both.
- [x] **Step 6:** Log the `claim.lua` expiry trap in `learnings.md`. Ask to commit: `feat: sell held seats with a final MySQL guard`.

### Task 4: booking-service: orders, replies and API

**Explain first:** orchestrator; state machine; how `WHERE status = <old>` makes a consumer idempotent.

**Files:** create `booking-service/` except `PaymentClient` and `PaymentWorker`; add the module to `pom.xml`. The `pom.xml` copies inventory-service's without Redis. Test: `TestcontainersConfig` (MySQL, Kafka), `OrderFlowIT.java`, `BookingApiIT.java`.

**Interfaces:**
- Consumes: Task 2's types.
- Produces:
  - `enum OrderStatus { AUTHORIZING, CONFIRMING, CAPTURING, CANCELLING, CONFIRMED, DECLINED, CANCELLED, CAPTURE_FAILED }`
  - `void OrderStore.create(SeatHeld event)`: a duplicate `order_ref` changes nothing. Use `ON DUPLICATE KEY UPDATE order_ref = order_ref`, not `INSERT IGNORE`, which also hides bad data.
  - `boolean OrderStore.move(String orderRef, OrderStatus from, OrderStatus to)`: false if 0 rows changed. Resets `attempts` to 0 and `next_attempt_at` to now.
  - `boolean OrderStore.move(String orderRef, OrderStatus from, OrderStatus to, SeatEvent command)`: also adds the command to the outbox in the same transaction, only if the row changed.
  - `GET /api/bookings/{orderRef}` with `X-User-Id` → `{"orderRef", "eventId", "seatId", "status"}`; 404 `{"error": "NOT_FOUND"}`; 400 without the header.

`V1__init.sql` (both tables with `utf8mb4_0900_bin`):
- `booking_order(order_ref VARCHAR(36) PK, event_id VARCHAR(36), seat_id VARCHAR(36), user_id VARCHAR(64), status VARCHAR(16), hold_expires_at TIMESTAMP(3), attempts INT DEFAULT 0, next_attempt_at TIMESTAMP(3), created_at TIMESTAMP(3))`, all NOT NULL, with `INDEX (status, next_attempt_at)`.
- `outbox`: the same columns and index as inventory's.

`SeatEventListener` (topic `seat-events`, group `booking-service`): `SeatHeld` → `create`; `SeatSold` → CONFIRMING to CAPTURING; `SeatRejected` → CONFIRMING to CANCELLING; a command → `UnreadableMessageException`. If a move returns false, log it at info level and carry on.

- [x] **Step 1:** Write `OrderFlowIT`, sending real Kafka messages, with `seatrush.kafka.retry-ms=5000`:
  - `heldSeatCreatesOrder`: AUTHORIZING, with `hold_expires_at` from the message.
  - `duplicateHeldKeepsState`: move to CONFIRMING, send `SeatHeld` again → still CONFIRMING, one row.
  - `soldMovesToCapturing` and `rejectedMovesToCancelling`.
  - `lateRejectionAfterSaleIsIgnored`: `SeatSold`, then `SeatRejected` → CAPTURING.
  - `moveWithCommandWritesOutboxOnce`: the same move twice → true, then false, one outbox row.
  - `unreadableMessageGoesToDltAndNextIsProcessed`: send broken JSON, a `SeatHeld` without `expiresAt`, then a good one, all with the same key → the first two are on `seat-events-dlt` and the third creates an order.
  - `temporaryFailureIsRetriedNotDeadLettered`: `OrderStore` spy throws `DataAccessResourceFailureException` once → the order exists and the DLT has no message for it.
- [x] **Step 2:** Write `BookingApiIT`: `ownerSeesOrder`, `otherUsersOrderIs404`, `unknownOrderIs404`, `missingUserHeaderIs400`.
- [x] **Step 3:** `.\mvnw.cmd -B -pl booking-service -am verify` → fails.
- [x] **Step 4:** Implement. Add `NewTopic` beans for `seat-events` and `seat-events-dlt` in the service that consumes it; inventory keeps its own `seat-events` bean, and both declare 3 partitions.
- [x] **Step 5:** Same command → passes.
- [x] **Step 6:** Ask to commit: `feat: booking-service with order states and dead-letter topic`.

### Task 5: booking-service: payment worker

**Explain first:** lease; why no transaction is open during an HTTP call; retry with backoff; compensation and the pivot in real code.

**Files:** create `PaymentClient.java`, `PaymentWorker.java`; extend `OrderRepository`, `OrderStore`, `pom.xml` (`spring-boot-starter-restclient`), `application.yml`. Test: `PaymentWorkerIT.java`, `PaymentClientTest.java`.

**Interfaces:**
- Consumes: Task 1's HTTP API, Task 4's `OrderStore`.
- Produces:
  - `PaymentStatus PaymentClient.authorize(String orderRef)`, `capture`, `cancel`. booking has its own `PaymentStatus` enum: services share messages, not classes. A 409 surfaces as `HttpClientErrorException.Conflict`; other failures as `RestClientException`.
  - `List<BookingOrder> OrderStore.claimDue(int limit)`: AUTHORIZING, CAPTURING and CANCELLING orders whose `next_attempt_at` has passed, oldest first, `FOR UPDATE SKIP LOCKED`, READ COMMITTED (bug 010). Adds 1 to `attempts` and sets `next_attempt_at` to now + 10s.
  - `void OrderStore.retryAt(String orderRef, OrderStatus expected, Instant when)`
  - `void PaymentWorker.runOnce()`: claims up to `seatrush.worker.batch-size` (50), handles them in parallel on virtual threads, and returns when all are done. `@Scheduled` every `seatrush.worker.poll-ms` (500).

| State | Result | Action |
|---|---|---|
| AUTHORIZING | hold deadline has passed | no call; → CANCELLING |
| | AUTHORIZED | → CONFIRMING + `ConfirmSeat` |
| | DECLINED | → DECLINED + `ReleaseSeat` |
| | 409 | → CANCELLING |
| CAPTURING | CAPTURED | → CONFIRMED |
| | 409, or the 10th attempt fails | → CAPTURE_FAILED, log an error |
| CANCELLING | CANCELLED or DECLINED | → CANCELLED |
| any | another failure | `retryAt` with backoff, log a warning |

- [x] **Step 1:** Write `PaymentClientTest` with a JDK `HttpServer` (no new library): `sendsPostAndReadsStatus`, `conflictIsConflict`, `slowReplyTimesOut` (server waits 5s → fails in under 4.5s).
- [x] **Step 2:** Write `PaymentWorkerIT` with `@MockitoBean PaymentClient` and polling set to 1h, calling `runOnce()`:
  - One test per row of the table above, checking the state and the outbox row.
  - `lostReplyIsRetried`: authorize throws, then returns AUTHORIZED → `next_attempt_at` is about 1s ahead after the first run; make it due and run again → CONFIRMING, one `ConfirmSeat`.
  - `deadlineDuringRetriesNeverAuthorizesAgain`: first call fails, deadline moves to the past → `authorize` was called once, `cancel` is called.
  - `claimedOrderIsNotTakenTwice`: `claimDue` twice in a row → the second is empty.
  - `expiredLeaseIsPickedUp`: claim, set `next_attempt_at` to the past, claim again → returned.
  - `slowPaymentsRunInParallel`: 20 orders with a 500ms authorize → `runOnce` takes under 5s (one by one would take 10s).
  - `noDatabaseConnectionIsHeldDuringPaymentCall`: the mock records Hikari's active connections → 0. (Changed while building: Spring's transaction check is per thread, so it would always say "no" inside a worker thread.)
- [x] **Step 3:** `.\mvnw.cmd -B -pl booking-service -am verify` → fails.
- [x] **Step 4:** Implement. The base URL is `seatrush.payment.base-url`, default `http://localhost:8083`. One order's unexpected error must be logged and must not stop the others.
- [x] **Step 5:** Same command → passes. Then remove the deadline check, watch its test fail, and restore it.
- [ ] **Step 6:** Ask to commit: `feat: drive payments from a leased worker with compensation`.

### Task 6: Run the whole saga

**Explain first:** what an end-to-end test proves that the service tests can't.

**Files:** create `docker/mysql-init/02-booking.sh`, `scripts/saga-smoke.sh` (LF, executable: `git update-index --chmod=+x`, bug 002); modify `docker-compose.yml`, `.github/workflows/ci.yml`, `README.md`, `docs/architecture.md`, `docs/known-limitations.md`, `docs/interview/resume-bullets.md`, `CLAUDE.md` (modules and M4 status).

- [ ] **Step 1:** Write `scripts/saga-smoke.sh` (bash and curl only; exits non-zero on the first failure; waits up to 60s per state):
  1. Seed 2 seats, hold the first → the booking becomes CONFIRMED and stats show `sold` = 1.
  2. Recreate payment-service with `PAYMENT_DECLINE_RATE=1`, hold the second seat → DECLINED.
  3. Another user holds the second seat within 10s → 200.
  4. Restore payment-service with decline rate 0, even if a check failed.
- [ ] **Step 2:** Add both services to Compose with ports on 127.0.0.1. payment-service maps `${PAYMENT_DECLINE_RATE:-0}`. booking-service depends on healthy MySQL and Kafka, and uses `SEATRUSH_PAYMENT_BASE_URL: http://payment-service:8083`.
- [ ] **Step 3:** `02-booking.sh` creates `seatrush_booking` the way `01-inventory.sh` does. On an existing volume, init scripts don't run, so run it once by hand. This keeps local data; `docker compose down -v` isn't needed:
  `docker compose exec mysql bash /docker-entrypoint-initdb.d/02-booking.sh`
- [ ] **Step 4:** `.\mvnw.cmd verify`, then `docker compose up -d --build --wait`, then `bash scripts/saga-smoke.sh` → exit 0.
- [ ] **Step 5:** Crash check, by hand: hold a seat, `docker compose kill booking-service` right after, start it again → the order still reaches a final state. Record what happened.
- [ ] **Step 6:** Mixed check: `PAYMENT_DECLINE_RATE=0.3`, hold 100 seats for 100 users, wait until no order is in progress → the number of CONFIRMED orders equals the `sold` count, and there are 0 CAPTURE_FAILED. Record the result, with machine details, in `docs/metrics.md`. This is a correctness check, not a speed test.
- [ ] **Step 7:** CI: build both new images, and run `scripts/saga-smoke.sh` after the current smoke test.
- [ ] **Step 8:** Update the docs listed above. Known limitations: in-memory payments, CONFIRMING has no timeout, nobody is alerted about DLT messages or CAPTURE_FAILED, a losing order can use up a user's limit after Redis data loss, and repeating a hold request shows EXPIRED after a sale. Mark decisions 020-024 as built.
- [ ] **Step 9:** Ask to commit: `ci: run the booking saga end to end`. Pushing is a separate question.

### Final review

- [ ] **Step 1:** Run the `/ponytail-audit` skill (`ponytail:ponytail-audit`). It reports only and changes nothing.
- [ ] **Step 2:** Share the findings, and agree with the user which to fix. Each bug fixed gets a regression test and a `docs/devlog/bugs/` entry.
- [ ] **Step 3:** `.\mvnw.cmd verify` and `bash scripts/saga-smoke.sh` pass again after the fixes.
