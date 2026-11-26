# SeatRush M1–M2: Foundation + MySQL-Lock Baseline — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stand up the monorepo, local infra and CI, and build "Approach A" — a single service selling seats with MySQL row locks — proven oversell-free by tests and measured with k6 to produce the baseline numbers.

**Architecture:** Maven multi-module monorepo. `common` holds shared event records (used from M3 on). `baseline-service` is a Spring Boot app with a seat table; purchase = one transaction doing `SELECT … FOR UPDATE` then update. docker-compose runs MySQL, Redis, Kafka now so later milestones plug in.

**Tech Stack:** Java 25, Spring Boot 4.x (latest stable — check start.spring.io at setup), Maven, Spring Data JPA, Flyway, MySQL 8.4, Testcontainers, JUnit 5, k6, Docker Compose, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-11-24-seatrush-design.md`

## Pending Approvals (per CLAUDE.md "Ask Before Deciding")
Flyway, Testcontainers and k6 are proposed, NOT yet approved. Before the task that first needs each one, stop, give the user 2-3 options with trade-offs, and log their choice in `docs/devlog/decisions/`. If they pick differently, adapt the task.

## Global Constraints
- Java 25 LTS; Spring Boot 4.x; `spring.threads.virtual.enabled=true` in every service.
- Base package `dev.seatrush`; Maven groupId `dev.seatrush`.
- Idempotency keys on all write APIs (`Idempotency-Key` header, required).
- Per-user limit: 4 seats per event.
- Zero oversells is the non-negotiable correctness property.
- `docker compose up` from a clean clone must work; CI must be green.

## Review Focus
1. Same `Idempotency-Key` retried (client timeout) → returns the original result, never a second seat. (Task 3 test `retrySameKeyReturnsSameResult`)
2. A user buying a 5th seat in one event → 409 `LIMIT_EXCEEDED`, even under concurrent requests from the same user. (Task 3 test `perUserLimitHoldsUnderConcurrency`)
3. Unknown event/seat id → 404, not 500. (Task 3 test `unknownSeatReturns404`)
4. Missing `Idempotency-Key` or `X-User-Id` header → 400. (Task 3 test `missingHeadersReturn400`)
5. DB connection pool exhaustion under k6 load → requests fail fast with 503, not hang (Hikari `connection-timeout: 2000`, mapped in Task 3; observed in Task 4 run).

---

### Task 1: Monorepo skeleton + docker-compose infra

**Files:**
- Create: `pom.xml` (parent; modules `common`, `baseline-service`; Java 25; Spring Boot 4 parent/BOM; Testcontainers BOM)
- Create: `common/pom.xml`, `common/src/main/java/dev/seatrush/common/events/SeatEvent.java`
- Create: `docker-compose.yml`, `.gitignore`, `README.md` (run instructions only)
- Test: `common/src/test/java/dev/seatrush/common/events/SeatEventTest.java`

**Interfaces:**
- Produces: `sealed interface SeatEvent permits SeatHeld, SeatReleased, PaymentSucceeded, PaymentFailed, BookingConfirmed` — each a record with `String eventId, String seatId, String orderRef, String userId, Instant at` (PaymentFailed adds `String reason`). Used from M3.

- [ ] **Step 1:** Write `SeatEventTest.describe()` — a `switch` over a `SeatEvent` with pattern matching returning the record's simple name; assert `describe(new SeatHeld(...)) == "SeatHeld"` for each permitted type (proves exhaustiveness compiles).
- [ ] **Step 2:** `mvn -q -pl common test` → FAIL (types missing).
- [ ] **Step 3:** Create the sealed interface and records.
- [ ] **Step 4:** `mvn -q -pl common test` → PASS.
- [ ] **Step 5:** Write `docker-compose.yml`: `mysql:8.4` (db `seatrush`, user/pass `seatrush`, port 3306, healthcheck `mysqladmin ping`), `redis:7.4` (6379), `apache/kafka:3.9` KRaft single node (9092). Run `docker compose up -d` then `docker compose ps` → all three `healthy`/`running`.
- [ ] **Step 6:** Ask the user whether to commit; if yes, commit `chore: monorepo skeleton, shared events, local infra` (no co-author trailer).

### Task 2: CI pipeline

**Files:**
- Create: `.github/workflows/ci.yml`

- [ ] **Step 1:** Workflow on push/PR: `actions/setup-java@v4` (temurin 25, maven cache) → `mvn -B verify` (Testcontainers works on `ubuntu-latest` Docker) → `docker build` for each service with a Dockerfile.
- [ ] **Step 2:** Validate locally with `mvn -B verify` → BUILD SUCCESS. (CI goes green after the user pushes to GitHub.)
- [ ] **Step 3:** Ask the user whether to commit; if yes, commit `ci: build and test on GitHub Actions` (no co-author trailer).

### Task 3: Baseline purchase service (Approach A)

**Files:**
- Create: `baseline-service/pom.xml`, `Dockerfile`
- Create: `baseline-service/src/main/resources/application.yml`, `db/migration/V1__init.sql`
- Create: `.../baseline/BaselineApplication.java`, `PurchaseController.java`, `PurchaseService.java`, `SeatRepository.java`, `Seat.java`, `Purchase.java`, `PurchaseRepository.java`, `SeedController.java`, `ApiErrors.java`
- Test: `baseline-service/src/test/java/dev/seatrush/baseline/PurchaseConcurrencyIT.java`, `PurchaseApiIT.java`

**Schema (V1):**
- `seat(id VARCHAR(36) PK, event_id VARCHAR(36), label VARCHAR(16), status ENUM('AVAILABLE','SOLD'), owner_user_id VARCHAR(64) NULL, INDEX(event_id))`
- `purchase(idempotency_key VARCHAR(64) PK, user_id VARCHAR(64), event_id VARCHAR(36), seat_id VARCHAR(36), outcome VARCHAR(16), created_at TIMESTAMP)`

**Interfaces:**
- `POST /api/baseline/events/{eventId}/seats/{seatId}/purchase` headers `Idempotency-Key`, `X-User-Id` → 200 `{"seatId","status":"SOLD"}` | 409 `{"error":"SEAT_TAKEN"|"LIMIT_EXCEEDED"}` | 404 | 400 | 503
- `POST /api/baseline/events/{eventId}/seed?seats=N` → creates N AVAILABLE seats, returns ids (test/load-test helper; profile `!prod`)
- `GET /api/baseline/events/{eventId}/stats` → `{"sold":n,"available":m,"oversold":k}` where `oversold` = seats with >1 purchase row of outcome SOLD (must be 0)
- `PurchaseService.purchase(String eventId, String seatId, String userId, String idemKey): PurchaseResult` (`sealed: Sold | Taken | LimitExceeded`)

- [ ] **Step 1: Write failing tests** (Testcontainers MySQL 8.4, `@SpringBootTest(webEnvironment=RANDOM_PORT)`):
  - `PurchaseConcurrencyIT.thousandBuyersHundredSeatsZeroOversell`: seed 100 seats; 1000 virtual-thread tasks, distinct users, each picks a random seat; assert `stats.sold == 100` at most and `oversold == 0`, and count of 200 responses == `sold`.
  - `PurchaseConcurrencyIT.perUserLimitHoldsUnderConcurrency`: one user fires 20 concurrent buys on 20 different seats → exactly 4 succeed.
  - `PurchaseApiIT.retrySameKeyReturnsSameResult`, `unknownSeatReturns404`, `missingHeadersReturn400`.
- [ ] **Step 2:** `mvn -pl baseline-service verify` → FAIL.
- [ ] **Step 3: Implement.** In one `@Transactional` method: idempotency lookup first (return stored outcome); `SELECT … FOR UPDATE` on the user's SOLD seats count for the event (lock via `@Lock(PESSIMISTIC_WRITE)` query) — to serialize per-user limit, lock the seat row *and* check count; then lock seat row; if AVAILABLE and count<4 → mark SOLD, insert purchase. Duplicate-key on `purchase` PK (racing same key) → reload and return stored outcome. Hikari `maximum-pool-size: 20`, `connection-timeout: 2000`; `CannotGetJdbcConnectionException`/`SQLTransientConnectionException` → 503 in `ApiErrors`.
- [ ] **Step 4:** `mvn -pl baseline-service verify` → all 5 PASS.
- [ ] **Step 5:** Dockerfile (eclipse-temurin:25-jre, layered jar); add `baseline-service` to compose on port 8080. `docker compose up -d --build` → `curl -X POST localhost:8080/api/baseline/events/e1/seed?seats=500` returns 500 ids.
- [ ] **Step 6:** Ask the user whether to commit; if yes, commit `feat: MySQL-lock baseline purchase service with idempotency` (no co-author trailer).

### Task 4: k6 baseline benchmark + ADR

**Files:**
- Create: `loadtest/flash-sale.js`, `loadtest/README.md`, `docs/metrics.md`, `docs/devlog/decisions/NNN-mysql-lock-baseline.md`

- [ ] **Step 1:** k6 script: setup seeds 500 seats on a fresh event; `ramping-arrival-rate` to 5,000 req/s over 60s, each VU = unique user id, random seat, unique idempotency key; teardown fetches `/stats` and `check(oversold === 0)`; thresholds `checks==1.0`.
- [ ] **Step 2:** Run `docker compose up -d --build && k6 run loadtest/flash-sale.js` → exits 0; `oversold 0`.
- [ ] **Step 3:** Record achieved req/s, p50/p99, error/503 rate, machine specs in `docs/metrics.md` (these are the "before" numbers).
- [ ] **Step 4:** Decision log entry: context, decision (pessimistic locks as baseline), consequences (observed bottleneck, numbers), alternatives (optimistic version column, Redis — M3).
- [ ] **Step 5:** Ask the user whether to commit; if yes, commit `perf: k6 flash-sale baseline results and ADR` (no co-author trailer).

---
Next plans (separate files, written when M2 lands): M3 Redis Lua claim + outbox; M4 saga + payment mock + DLQ; M5 waiting room; M6 reconciler, chaos, Grafana, final benchmark.
