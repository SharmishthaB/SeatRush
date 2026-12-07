# SeatRush M3: Inventory Service (Redis Lua Claim + Transactional Outbox): Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A new `inventory-service` that holds seats with an atomic Redis Lua script, records each hold and a `SeatHeld` outbox row in one MySQL transaction, relays the outbox to Kafka, and is measured with the same k6 script and machine as the M2 baseline.

**Architecture:** Request → idempotency lookup (MySQL) → Lua claim (Redis: seat exists, seat free, user under limit, set hold with TTL) → one MySQL transaction (hold row + outbox row) → on MySQL failure, Lua release (decision 013). A `@Scheduled` poller sends unsent outbox rows to Kafka topic `seat-events` (decision 015). Only winners write to MySQL; losers do one indexed idempotency read, then are rejected by Redis.

**Tech Stack:** Java 25, Spring Boot 4.2, Spring Data Redis (Lettuce), Spring for Apache Kafka (decision 014), Spring Data JPA, Flyway, MySQL 8.4, Redis 7.4, Kafka 4.1 (KRaft), Testcontainers, k6.

**Spec:** `docs/superpowers/specs/2026-11-24-seatrush-design.md` (milestone 3). Decisions 013–016 in `docs/devlog/decisions/`.

**Teaching approach (user's working style):** one task at a time. Before each task, explain in plain language what it builds and why, define new terms once, then pause for questions. Commit only when the user asks.

## Global Constraints
- Java 25; Spring Boot 4.x; `spring.threads.virtual.enabled=true`.
- Base package `dev.seatrush.inventory`; Maven groupId `dev.seatrush`; module `inventory-service`; port 8081.
- Hold TTL 5 min (300 s); per-user limit 4 seats per event.
- `Idempotency-Key` and `X-User-Id` headers required on writes (400 if missing); reused key with a different request → 422 (decision 010).
- Zero double-holds is the non-negotiable property: a seat is never held by two orders at once.
- Secrets from env vars only; `docker compose up` from a clean clone must work; CI green.
- Out of scope (M4+): payment, booking saga, selling, consumers, DLQ, reconciler, waiting room.

## Review Focus
1. Same `Idempotency-Key` retried, including two copies arriving concurrently → same orderRef (or 409 `IN_PROGRESS`), one hold; never a hold MySQL has but Redis freed. (Task 2 `concurrentRetrySameKeyReturnsSameHold`)
2. MySQL down/failing after the Redis claim succeeds → seat is released in Redis and the client gets 503, not a stuck seat. (Task 2 `mysqlFailureReleasesRedisHold`)
3. A user's holds that expired must not count toward the 4-seat limit. (Task 1 `expiredHoldsDoNotCountTowardLimit`)
4. Kafka down → holds still succeed; outbox rows stay unsent and go out once Kafka returns. (Task 3 `kafkaFailureLeavesRowUnsent`)
5. Hold on an event that was never seeded / unknown seat → 404, not 500 or a phantom hold. (Task 1 `unknownSeatIsNotFound`, Task 2 `unknownSeatReturns404`)

---

### Task 1: Module skeleton + Redis Lua claim/release

**Explain first:** atomicity of Lua scripts in Redis (Redis runs one command/script at a time, so the check-then-set can't interleave); TTL; hash tags `{eventId}`; lazy expiry in a sorted set.

**Files:**
- Modify: `pom.xml` (add module `inventory-service`)
- Create: `inventory-service/pom.xml` (webmvc, data-jpa, flyway + flyway-mysql, mysql-connector-j, data-redis, spring-kafka, `common`; test: starter-test, spring-boot-testcontainers, testcontainers-mysql, testcontainers-kafka; failsafe like baseline)
- Create: `inventory-service/src/main/java/dev/seatrush/inventory/InventoryApplication.java`
- Create: `inventory-service/src/main/resources/redis/claim.lua`, `release.lua`
- Create: `inventory-service/src/main/java/dev/seatrush/inventory/RedisInventory.java`
- Create: `inventory-service/src/main/resources/application.yml` (virtual threads, Hikari 20 / 2000 ms like baseline, `ddl-auto: validate`, `open-in-view: false`, `seatrush.hold-ttl-seconds: 300`, `seatrush.user-limit: 4`)
- Test: `inventory-service/src/test/java/dev/seatrush/inventory/TestcontainersConfig.java` (MySQL 8.4, `redis:7.4` as `GenericContainer` with `@ServiceConnection(name = "redis")`, `apache/kafka:4.1.0` `KafkaContainer`)
- Test: `inventory-service/src/test/java/dev/seatrush/inventory/RedisInventoryIT.java`

**Interfaces:**
- Produces: `enum ClaimResult { HELD, ALREADY_YOURS, TAKEN, LIMIT_EXCEEDED, NOT_FOUND }`
- Produces: `RedisInventory.addSeats(String eventId, List<String> seatIds)`
- Produces: `ClaimResult RedisInventory.claim(String eventId, String seatId, String userId, String orderRef, Instant now)`
- Produces: `void RedisInventory.release(String eventId, String seatId, String userId, String orderRef)`
- Produces: `long RedisInventory.countHolds(String eventId)` (number of live `hold:{eventId}:*` keys, via `SCAN`; test/stats only)

Keys (decision 016): `seats:{eventId}` (set), `hold:{eventId}:{seatId}` (string orderRef, `EX ttl`), `user:{eventId}:{userId}` (zset member seatId, score = expiry epoch ms).

`claim.lua` order: `SISMEMBER` seats → `NOT_FOUND`; `GET` hold == orderRef → `ALREADY_YOURS`; hold exists → `TAKEN`; `ZREMRANGEBYSCORE user -inf now` then `ZCARD >= limit` → `LIMIT_EXCEEDED`; `SET hold orderRef EX ttl` + `ZADD user expiry seatId` + `PEXPIRE user ttl` → `HELD`.
`release.lua`: only if `GET hold == orderRef`: `DEL hold`, `ZREM user seatId` (never delete someone else's hold).

- [ ] **Step 1:** Write `RedisInventoryIT` tests: `claimFreeSeatHolds` (HELD); `secondOrderOnSameSeatIsTaken` (TAKEN); `sameOrderRefIsAlreadyYours`; `fifthHoldIsLimitExceeded` (4× HELD then LIMIT_EXCEEDED); `expiredHoldsDoNotCountTowardLimit` (4 holds with `now`, 5th claim with `now + 301s` → HELD); `unknownSeatIsNotFound`; `releaseOnlyRemovesOwnHold` (release with wrong orderRef leaves hold; right orderRef frees seat → new claim HELD); `thousandParallelClaimsOnHundredSeatsHoldEachOnce` (1,000 virtual-thread claims, distinct users, 100 seats → exactly 100 HELD, `countHolds == 100`). Calls the bean directly, no HTTP (avoids bug 003).
- [ ] **Step 2:** `.\mvnw.cmd -pl inventory-service -am verify` → FAIL (classes missing).
- [ ] **Step 3:** Implement module, scripts (`DefaultRedisScript<String>` loaded from classpath), `RedisInventory`.
- [ ] **Step 4:** Same command → PASS, report counts.
- [ ] **Step 5:** Devlog/learnings entry (Lua atomicity); ask whether to commit `feat: inventory-service with Redis Lua seat claim`.

### Task 2: Hold API + MySQL hold/outbox transaction + compensation

**Explain first:** dual-write problem; transactional outbox; compensation (decision 013); deterministic orderRef for idempotency.

**Files:**
- Create: `inventory-service/src/main/resources/db/migration/V1__init.sql`
- Create: `.../inventory/Hold.java`, `HoldRepository.java`, `OutboxEvent.java`, `OutboxRepository.java`, `HoldService.java`, `HoldController.java`, `ApiErrors.java`, `HoldStore.java`
- Test: `.../inventory/HoldApiIT.java`

Schema (`V1__init.sql`):
- `seat(id VARCHAR(36) PK, event_id VARCHAR(36) NOT NULL, label VARCHAR(16) NOT NULL, INDEX(event_id))`
- `hold(order_ref VARCHAR(36) PK, idempotency_key VARCHAR(64) UNIQUE NOT NULL, user_id, event_id, seat_id, expires_at TIMESTAMP(3), created_at TIMESTAMP(3))`
- `outbox(id BIGINT AUTO_INCREMENT PK, aggregate_id VARCHAR(36) NOT NULL /* eventId, Kafka key */, event_type VARCHAR(32) NOT NULL, payload JSON NOT NULL, created_at TIMESTAMP(3), sent_at TIMESTAMP(3) NULL, INDEX(sent_at, id))`

Separate database `seatrush_inventory` (database-per-service): created by `docker/mysql-init/01-inventory.sh` mounted at `/docker-entrypoint-initdb.d` in compose (runs only on an empty volume: document `docker compose down -v` in README).

**Interfaces:**
- Consumes: `RedisInventory` (Task 1).
- Produces: `POST /api/inventory/events/{eventId}/seed?seats=N` → 200 JSON array of seat ids (MySQL rows + `addSeats`).
- Produces: `POST /api/inventory/events/{eventId}/seats/{seatId}/hold` (headers `X-User-Id`, `Idempotency-Key`) → 200 `{"orderRef","seatId","status":"HELD","expiresAt"}`; 409 `{"error":"TAKEN"|"LIMIT_EXCEEDED"|"IN_PROGRESS"}`; 404; 400; 422; 503 on DB unavailable.
- Produces: `GET /api/inventory/events/{eventId}/stats` → `{"held": <countHolds>, "holdRows": <MySQL hold rows>, "doubleHeld": <seat_ids with >1 unexpired hold row>}`.
- Produces: `OutboxRepository.findBatchToSend(int limit)` → `List<OutboxEvent>` (native `SELECT ... WHERE sent_at IS NULL ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED`), used by Task 3.
- Produces: outbox `payload` = JSON of `common` `SeatHeld(eventId, seatId, orderRef, userId, at)`, `event_type = "SeatHeld"`.

`HoldService.hold(eventId, seatId, userId, key)` flow:
1. `orderRef = UUID.nameUUIDFromBytes((userId + ":" + key).getBytes(UTF_8))`: same user+key always gives the same orderRef, so a concurrent retry gets `ALREADY_YOURS` from Lua.
2. Existing hold row for `key`: same user/event/seat → return it (`status` = `"EXPIRED"` if `expires_at` is past, else `"HELD"`); different → 422.
3. `claim(...)`: TAKEN/LIMIT_EXCEEDED → 409, NOT_FOUND → 404.
   - `ALREADY_YOURS` → **never write** (a write here could resurrect a hold the first copy already released): return the saved row if it exists, else 409 `{"error":"IN_PROGRESS"}` so the client retries.
4. `HoldStore.save(...)` (`@Transactional`, separate bean so the proxy applies): insert hold + outbox row.
   - `DataIntegrityViolationException` on `idempotency_key` → another request with this key won: re-read the row and apply step 2's check. Same user/event/seat → return it; otherwise `release(...)` our Redis hold and return 422 (the key is global, decision 010).
   - Any other exception → `release(...)`, rethrow (→ 503 / 500 through `ApiErrors`).

- [ ] **Step 1:** Write `HoldApiIT` tests: `holdReturnsOrderRefAndWritesOutboxRow`; `retrySameKeyReturnsSameHold`; `concurrentRetrySameKeyReturnsSameHold` (10 parallel same key → each 200 with the same orderRef or 409 `IN_PROGRESS`; at least one 200; exactly 1 hold row, 1 outbox row); `sameKeyTwoUsersConcurrentlyNeverSharesHold` (users A and B, same key, different seats, in parallel → one 200, the other 422; the 422 user's seat is free again in Redis); `retryAfterExpiryReportsExpired` (set the row's `expires_at` in the past → retry returns `"status":"EXPIRED"`); `reusedKeyDifferentSeatReturns422`; `takenSeatReturns409`; `fifthSeatReturns409LimitExceeded`; `unknownSeatReturns404`; `missingHeadersReturn400`; `mysqlFailureReleasesRedisHold` (`@MockitoSpyBean HoldStore` throws on save → 5xx, then a different user's claim on the seat → 200).
- [ ] **Step 2:** `.\mvnw.cmd -pl inventory-service -am verify` → FAIL.
- [ ] **Step 3:** Implement migration, entities, repositories, `HoldStore`, `HoldService`, controller, `ApiErrors` (reuse the baseline's mapping style).
- [ ] **Step 4:** Same command → PASS, report counts.
- [ ] **Step 5:** Devlog entries (any bugs), qa.md questions; ask whether to commit `feat: hold API with transactional outbox and compensation`.

### Task 3: Outbox relay to Kafka

**Explain first:** at-least-once delivery; `FOR UPDATE SKIP LOCKED`; Kafka partition key = eventId (ordering per event); producer `acks=all` + idempotence.

**Files:**
- Create: `.../inventory/OutboxRelay.java`, `KafkaTopics.java` (`NewTopic seat-events`, 3 partitions, replication 1)
- Modify: `InventoryApplication.java` (`@EnableScheduling`), `application.yml` (`spring.kafka.producer`: String key/value serializers, `acks: all`, `enable.idempotence: true`; `seatrush.outbox.poll-ms: 1000`, `batch-size: 100`)
- Test: `.../inventory/OutboxRelayIT.java`

**Interfaces:**
- Consumes: `OutboxRepository.findBatchToSend(int)` (Task 2).
- Produces: `int OutboxRelay.relayBatch()` (`@Transactional`; send every row of the batch with `kafkaTemplate.send("seat-events", aggregateId, payload)` first, then wait on each future with `.get(2, SECONDS)` and set `sent_at` on the ones that succeeded; returns rows sent). One shared wait, and stopping the batch at the first synchronous send() failure, keep the DB connection (from the hold API's 20-connection pool) busy for ~2 s at worst, not minutes. Batch 100 so a sale's backlog drains in seconds. A `@Scheduled(fixedDelayString = "${seatrush.outbox.poll-ms}")` method calls it. On send failure: log with row id and leave that row unsent (no empty catch); it is retried next poll.

- [ ] **Step 1:** Write `OutboxRelayIT` tests: `heldSeatEventReachesKafka` (hold via API, consume from `seat-events` with a test `KafkaConsumer` within 10 s, JSON parses to `SeatHeld` with matching orderRef, key == eventId, row `sent_at` not null); `kafkaFailureLeavesRowUnsent` (`@MockitoSpyBean KafkaTemplate` send fails → `relayBatch()` returns 0 and `sent_at` stays null; after restoring, next `relayBatch()` returns 1).
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS, report counts.
- [ ] **Step 5:** Devlog + qa.md; ask whether to commit `feat: polling outbox relay to Kafka`.

### Task 4: Compose, CI, load test, metrics, docs

**Explain first:** why the comparison must use the same script, load and machine as M2; what "held" vs "sold" means for a fair comparison (M3 stops at the hold; payment lands in M4).

**Files:**
- Create: `inventory-service/Dockerfile` (copy of baseline's, port 8081), `docker/mysql-init/01-inventory.sh` (runs `mysql -uroot -p"$MYSQL_ROOT_PASSWORD"` with `CREATE DATABASE seatrush_inventory; GRANT ALL ON seatrush_inventory.* TO '$MYSQL_USER'@'%';`. A `.sh` because a `.sql` init file can't read env vars)
- Modify: `docker-compose.yml` (service `inventory-service`, depends on healthy mysql/redis/kafka; env `SPRING_DATASOURCE_*`, `SPRING_DATA_REDIS_HOST=redis`, `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:9092`; check Kafka's internal listener name in the current compose)
- Modify: `.github/workflows/ci.yml` (also `docker build inventory-service`)
- Modify: `loadtest/flash-sale.js`: env `SERVICE=baseline|inventory` picks prefix (`/api/baseline` vs `/api/inventory`), action (`purchase` vs `hold`), default base URL, and teardown check (baseline: `sold === 500 && oversold === 0`; inventory: `held === 500 && holdRows === 500 && doubleHeld === 0`). Baseline behaviour unchanged by default.
- Modify: `loadtest/README.md`, `docs/metrics.md`, `README.md`, `docs/architecture.md` (Mermaid with Redis, outbox, Kafka), `docs/known-limitations.md` (Redis/MySQL drift window until M6, holds ≠ sales, single-machine numbers), `docs/interview/resume-bullets.md`, `docs/interview/qa.md`, decision 012 note not superseded (baseline still valid).

- [ ] **Step 1:** `.\mvnw.cmd verify` → all modules PASS (report counts).
- [ ] **Step 2:** `docker compose down -v`, `.\mvnw.cmd package -DskipTests`, `docker compose up -d --build` → all services healthy; manual smoke: seed, hold 200, same key 200 same orderRef, other user 409, stats `doubleHeld: 0`; `kafka-console-consumer` shows the `SeatHeld` JSON.
- [ ] **Step 3:** Rerun the baseline with `SERVICE=baseline` (exit 0) to confirm the script change didn't alter it.
- [ ] **Step 4:** k6 `SERVICE=inventory` twice, same machine, Docker VM settings recorded → `docs/metrics.md` (req/s, p50/p95/p99, 200/409/503 split, dropped iterations, `doubleHeld`). Only measured numbers; note that M3 measures holds and M2 measured purchases.
- [ ] **Step 5:** Update docs listed above; ADR note comparing A vs M3 (new decision file only if a choice was made).
- [ ] **Step 6:** Ask whether to commit (`ci:`, `perf:`, `docs:` as separate commits).
