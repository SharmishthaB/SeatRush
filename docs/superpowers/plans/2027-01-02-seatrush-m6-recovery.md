# SeatRush M6: Recovery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show, with measurements, that SeatRush recovers when a service dies, payments are declined, or Redis loses its data.

**Architecture:** `HoldSweeper` in inventory-service becomes `Reconciler`, which repairs Redis from MySQL every 30s. Inventory and booking publish metrics that Prometheus collects and Grafana draws. A bash script breaks the running Compose stack on purpose and checks the result.

**Tech Stack:** Java 25, Spring Boot 4.2.0, Redis 7.4 (Lua), MySQL 8.4, Testcontainers, k6. New: `spring-boot-starter-actuator`, `micrometer-registry-prometheus` (versions managed by Spring Boot), `prom/prometheus:v3.17.0`, `grafana/grafana:13.4.1`.

**Spec:** `docs/superpowers/specs/2027-01-02-seatrush-m6-recovery-design.md`. Read it first. Decisions 032-034.

**Teaching approach:** one task at a time. Before each task, explain in plain language what it builds and why, define new terms once, then pause for questions. After each task, add what to review to `docs/devlog/review-todo.md` and stop.

## Global Constraints
- MySQL is the record; Redis is corrected to match. The reconciler never changes MySQL.
- Repair order: sold seats, then live holds, then the seat list.
- The job runs every 30s (`seatrush.sweep-ms`, unchanged). A hold without a MySQL row is freed only after 60s.
- Metrics only in inventory-service and booking-service. Only `health` and `prometheus` are exposed.
- Prometheus and Grafana start only with `--profile monitoring`. Ports are bound to 127.0.0.1.
- The chaos script runs locally, not in CI. No other new dependencies.
- **Commit only when the user asks.** "Ask to commit" steps suggest a message. Never use `docs:` and never credit Claude.
- Devlog, `learnings.md` and `qa.md` are updated in the same turn as the event.
- Load tests: laptop on mains power, heavy apps closed, two warm-ups, one run at a time, no monitoring containers. Only measured numbers go in `docs/metrics.md`.
- Run commands from the repository root, with Docker Desktop running. Examples use `.\mvnw.cmd`.

## Review Focus
1. A seat was sold less than 5 minutes ago, so its hold row is still live → it counts as sold, not as a conflict. (Task 1, `justSoldSeatIsNotAConflict`)
2. A buyer has a sold seat and live holds when Redis is wiped → they still can't exceed 4 seats. (Task 1, `seatLimitSurvivesAWipe`)
3. A released hold is missing from Redis → it is not restored. (Task 1, `releasedHoldIsNotRestored`)
4. The repair fails halfway → sold seats can't be claimed in the meantime. (Task 1, `failedRepairKeepsSeatsUnclaimable`)
5. A buyer's holds are restored in any order → their seat count lasts until the latest one ends. (Task 1, `seatCountLastsUntilTheLatestHoldEnds`)

## Files
| Where | Files |
|---|---|
| `inventory-service/src/main/java/dev/seatrush/inventory/` | `HoldSweeper` renamed to `Reconciler`; new `Drift`, `SeatOwner`; change `RedisInventory`, `SeatRepository`, `HoldRepository` |
| `inventory-service/src/main/resources/` | new `redis/restore.lua`; change `application.yml` |
| `inventory-service/src/test/java/dev/seatrush/inventory/` | `HoldSweeperIT` renamed to `ReconcilerIT`; new `MetricsIT` |
| `common/` | `pom.xml`, `KafkaErrorConfig`, `OutboxRepository`; new `outbox/OutboxMetrics` |
| `booking-service/` | `OrderRepository`, `application.yml`, `OrderFlowIT`; new `OrderMetrics`, `BookingMetricsIT` |
| `docker/` | new `prometheus/prometheus.yml`, `grafana/provisioning/datasources/prometheus.yml`, `grafana/provisioning/dashboards/seatrush.yml`, `grafana/dashboards/seatrush.json` |
| `scripts/` | new `lib.sh`, `chaos.sh`; change `saga-smoke.sh` |
| Stack and docs | `docker-compose.yml`, `README.md`, files under `docs/` |

---

### Task 1: Reconciler

**Explain first:** drift; why MySQL is the record; why the seat list is restored last; why a repair must be safe to repeat.

**Interfaces, produces:**
- `enum Drift { STRANDED, SALE_MISSING, HOLD_MISSING, SEAT_NOT_LISTED, HOLD_CONFLICT, SOLD_ONLY_IN_REDIS }`. The last two are only counted.
- `Map<Drift, Integer> Reconciler.reconcile()`: one run. Every kind is a key, 0 if none. Exceptions are not caught, so a failed run stops before the seat list and Spring logs it. `@Scheduled(fixedRateString = "${seatrush.sweep-ms}") void run()` calls it, and logs a warning with the counts if any is above 0.
- `public record SeatOwner(String eventId, String seatId, String orderRef, String userId, Instant expiresAt)`: `expiresAt` is null for a sold seat.
- `RedisInventory`:
  - `record RedisHold(String orderRef, long secondsLeft)`; `secondsLeft` is -1 for a sold seat.
  - `Map<String, RedisHold> allHolds()` replaces `unsoldHoldsOlderThan`: same SCAN, no filter except keys that vanished. Keep the `shortcut:` comment.
  - `String restore(SeatOwner owner)`: runs `restore.lua`, returns `OK`, `RESTORED` or `CONFLICT`.
  - `long countSeats(String eventId)`: `SCARD`. `addSeats` now returns the number added (`long`).
  - `holdKey` becomes package-private, so `Reconciler` can look up a seat in `allHolds()`.
- `SeatRepository`:
  - `List<SeatOwner> findSoldSeats()`: seats with `soldOrderRef`, `LEFT JOIN Hold` on the order number for the user, `COALESCE(h.userId, '')`. A sale must be restored even if its buyer is unknown.
  - `List<Object[]> countSeatsPerEvent()` (event ID, count) and `List<String> findIdsByEvent(String eventId)`.
- `HoldRepository.findLiveHolds(Instant now)` → `List<SeatOwner>`: `expiresAt > now`, and only for seats with `soldOrderRef IS NULL`.

**One run, in this order:**
1. `allHolds()` first, then the MySQL queries, so a hold made meanwhile isn't mistaken for a stranded one.
2. Free stranded holds, as `HoldSweeper` does today.
3. Count `SOLD_ONLY_IN_REDIS`: no expiry in Redis, and no sold seat in MySQL with that key.
4. For each sold seat whose Redis entry isn't this order without expiry: `restore`. Count `RESTORED` as `SALE_MISSING`.
5. For each live hold whose Redis entry isn't this order: `restore`. `RESTORED` → `HOLD_MISSING`, `CONFLICT` → `HOLD_CONFLICT`.
6. For each event where `countSeats` differs from MySQL: `addSeats` with all its IDs. Add the number returned to `SEAT_NOT_LISTED`.

`restore.lua` checks again by itself, because Redis may have changed since step 1:
```lua
-- Puts a sale or a live hold from MySQL back into Redis, with the buyer's seat count.
-- KEYS[1] hold:{eventId}:{seatId}  KEYS[2] user:{eventId}:{userId}   ARGV: orderRef, seatId, end of the hold in ms or 'sold'
local holder = redis.call('GET', KEYS[1])
if ARGV[3] == 'sold' then
    if holder == ARGV[1] and redis.call('TTL', KEYS[1]) == -1 then return 'OK' end
    redis.call('SET', KEYS[1], ARGV[1]) -- MySQL decides who bought it, so this may replace another order
    redis.call('ZADD', KEYS[2], '+inf', ARGV[2])
    redis.call('PERSIST', KEYS[2])
    return 'RESTORED'
end
if holder == ARGV[1] then return 'OK' end
if holder then return 'CONFLICT' end -- never take a seat from a newer buyer
redis.call('SET', KEYS[1], ARGV[1], 'PXAT', ARGV[3])
redis.call('ZADD', KEYS[2], ARGV[3], ARGV[2])
local latest = redis.call('ZREVRANGE', KEYS[2], 0, 0, 'WITHSCORES')[2]
if latest ~= 'inf' then redis.call('PEXPIREAT', KEYS[2], latest) end -- a list with a sold seat never expires
return 'RESTORED'
```

- [x] **Step 1:** Settle the uncommitted files with the user, then, with their OK, `git fetch` and create branch `m6-recovery` from `origin/main`. Check that `origin/main` contains M5 (`git merge-base --is-ancestor a8c0239 origin/main`).
- [x] **Step 2:** `git mv` `HoldSweeper` and `HoldSweeperIT` to the new names. In `ReconcilerIT`, set `seatrush.sweep-ms=3600000`, and before each test run `FLUSHALL` and delete all rows from `hold` and `seat`, so counts belong to one test. Keep the four existing tests, calling `reconcile()`.
- [x] **Step 3:** Add the new tests. Setup: seats saved in MySQL and Redis, holds made with `claim` and `HoldStore.save`, sales with `confirm` and an `UPDATE seat`. "Wipe" means `FLUSHALL`. A claim by bob checks the result.
  - `soldSeatIsRestoredAfterAWipe`: bob gets `TAKEN`; the hold key's TTL is -1; `SALE_MISSING` is 1.
  - `saleMissingFromAnOldSnapshotIsRestored`: parameterized: the key is missing, still has a TTL, or names another order → it names the MySQL order, TTL -1.
  - `liveHoldIsRestoredWithItsOriginalEnd`: a hold with 100s left → bob gets `TAKEN`, and `PEXPIRETIME` equals the row's `expires_at` in ms.
  - `seatListIsRestored`: 3 seats, wipe → bob's claim of a free seat is `HELD`; `SEAT_NOT_LISTED` is 3.
  - `failedRepairKeepsSeatsUnclaimable`: wipe, then a spied `RedisInventory.restore` throws → `reconcile()` throws, and bob gets `NOT_FOUND` for the sold seat. With the spy reset, the next run gives `TAKEN`.
  - `newerBuyersHoldIsKept`: alice's hold row is live, Redis names bob's order → Redis still names bob; `HOLD_CONFLICT` is 1.
  - `justSoldSeatIsNotAConflict`: sold, hold row still live, nothing lost → every count is 0.
  - `releasedHoldIsNotRestored`: `holds.expire` then `release` → bob gets `HELD` after a run.
  - `seatLimitSurvivesAWipe`: alice has 1 sold and 3 held seats, wipe, run → her 5th claim is `LIMIT_EXCEEDED`.
  - `seatCountLastsUntilTheLatestHoldEnds`: holds ending in 100s and 200s, both insertion orders → the `user:` key's `PEXPIRETIME` equals the later end.
  - `saleOnlyInRedisIsCountedNotChanged`: `confirm` without MySQL → `SOLD_ONLY_IN_REDIS` is 1 and the key is unchanged.
  - `secondRunFindsNothing`: a wipe with sold, held and free seats; run twice → every count is 0 the second time.
- [x] **Step 4:** `.\mvnw.cmd -B -pl inventory-service -am verify` → fails to compile.
- [x] **Step 5:** Implement.
- [x] **Step 6:** Same command → passes. Report the counts.
- [x] **Step 7:** Move step 6 of the run (the seat list) to the front, watch `failedRepairKeepsSeatsUnclaimable` fail, and move it back.
- [x] **Step 8:** Update the `HoldSweeper` entry in `docs/architecture.md`, the M3 and M4 entries in `known-limitations.md` that M6 changes, and `learnings.md` and `qa.md`. Ask to commit: `feat: repair Redis from MySQL after data loss`.

### Task 2: Metrics

**Explain first:** counter, gauge and timer; why Prometheus asks for the numbers instead of being sent them; what p99 means.

**Interfaces:**
- Consumes: `Reconciler.reconcile()`, `Drift`.
- Produces, as Prometheus names (Java names use dots, without `_total` and `_seconds`):

| Prometheus name | Type and labels | Where |
|---|---|---|
| `seatrush_drift_found` | gauge, `kind`, set by each finished run | `Reconciler` |
| `seatrush_drift_repaired_total` | counter, `kind`, for the four repaired kinds | `Reconciler` |
| `seatrush_reconciler_run_seconds_count`, `_sum` | timer; records finished runs only | `Reconciler.run` |
| `seatrush_outbox_unsent` | gauge | `OutboxMetrics implements MeterBinder`, using new `long OutboxRepository.countBySentAtIsNull()` |
| `seatrush_dead_letters_total` | counter, `topic` | `KafkaErrorConfig`, after the recoverer has sent the message |
| `seatrush_orders` | gauge, `status`: AUTHORIZING, CONFIRMING, CAPTURING, CANCELLING, CAPTURE_FAILED | `OrderMetrics implements MeterBinder`, using new `long OrderRepository.countByStatus(OrderStatus)` |
| `http_server_requests_seconds_*` | built in | both services |

- `kind` is the `Drift` name in lower case. Register every `kind` at startup, so a missing line never looks like zero.

- [x] **Step 1:** Add `spring-boot-starter-actuator` and `io.micrometer:micrometer-registry-prometheus` to `common/pom.xml`, with no versions.
- [x] **Step 2:** Write the tests. Spring Boot may switch metric export off in tests, so set `management.prometheus.metrics.export.enabled=true` in both classes; if the page still returns 404, look up the Boot 4.2 test annotation in its docs.
  - `MetricsIT.pageShowsReconcilerAndOutbox`: after one `run()`, `GET /actuator/prometheus` is 200 and contains `seatrush_drift_found` for all six kinds, `seatrush_reconciler_run_seconds_count` and `seatrush_outbox_unsent`.
  - `MetricsIT.repairIsCounted`: wipe a sold seat, `run()` twice → `drift_repaired{kind="sale_missing"}` rose by 1 and `drift_found{kind="sale_missing"}` is 0.
  - `MetricsIT.failedRunIsNotCounted`: a throwing `restore` → the timer count doesn't change.
  - `MetricsIT.otherActuatorPagesAreHidden`: `/actuator/env` and `/actuator/heapdump` return 404.
  - `BookingMetricsIT.ordersAreCountedByStatus`: with the payment worker off, one new order → `seatrush_orders{status="AUTHORIZING"}` rose by 1; `/actuator/env` is 404.
  - `OrderFlowIT.unreadableMessageGoesToDltAndNextIsProcessed`: also, the `seatrush.dead.letters` counter for `seat-events` rose by 3.
- [x] **Step 3:** `.\mvnw.cmd -B -pl inventory-service,booking-service -am verify` → the new tests fail.
- [x] **Step 4:** Implement. In both `application.yml` files set `management.endpoints.web.exposure.include: health,prometheus` and `management.metrics.distribution.percentiles-histogram.http.server.requests: true` (needed for p99).
- [x] **Step 5:** `.\mvnw.cmd -B verify` → everything passes. Report the counts.
- [x] **Step 6:** Note in `known-limitations.md`: the metrics page has no login, and while MySQL is down the order and outbox numbers are missing. Ask to commit: `feat: publish recovery metrics`.

### Task 3: Dashboard, and the cost of a run

**Explain first:** how Prometheus finds the services; what a Compose profile is; how to read each panel.

**Interfaces:**
- Consumes: metric names from Task 2.
- Produces: `docker compose --profile monitoring up -d` starts Prometheus on 9090 and Grafana on 3000.

- [x] **Step 1:** Write `prometheus.yml`: `scrape_interval: 5s`, `metrics_path: /actuator/prometheus`, jobs `inventory-service` (`inventory-service:8081`) and `booking-service` (`booking-service:8082`).
- [x] **Step 2:** Write the two Grafana provisioning files and `seatrush.json`, with the seven panels from the spec's Part 2 table. Hold panels filter on `job="inventory-service"` and `uri="/api/inventory/events/{eventId}/seats/{seatId}/hold"`; p99 uses `histogram_quantile(0.99, ...)` over 1 minute. Dead letters use `or vector(0)`, because that counter appears only after the first message.
- [x] **Step 3:** Add both containers to `docker-compose.yml` with `profiles: [monitoring]`, 127.0.0.1 ports and read-only mounts. Grafana: `GF_AUTH_ANONYMOUS_ENABLED=true`, `GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer`, `GF_AUTH_DISABLE_LOGIN_FORM=true`, `GF_AUTH_BASIC_ENABLED=false` (the last one also blocks the default admin password).
- [x] **Step 4:** Check:
  - `docker compose config --services` doesn't list them; with `--profile monitoring` it does.
  - Start the stack. `curl -s localhost:9090/api/v1/targets` shows both jobs with `"health":"up"`.
  - `curl -s localhost:3000/api/search` lists the dashboard. `curl -s -o /dev/null -w '%{http_code}' -u admin:admin localhost:3000/api/admin/settings` is not 200.
  - Run `bash scripts/saga-smoke.sh`, and look at every panel together with the user.
- [x] **Step 5:** Measure one run with 10,000 sold seats. Seed event `cost-<time>` with 10,000 seats and mark them sold with SQL (`sold_order_ref = UUID()`). From the timer's `_sum` and `_count`, record the run that restores them and the average of the next three. Record it in `docs/metrics.md`. Afterwards delete only that event's rows and Redis keys. **If a later run takes over 10s, stop and ask the user.**
- [x] **Step 6:** Add the dashboard to `README.md` and `docs/architecture.md`. Ask to commit: `feat: Grafana dashboard for drift and stuck orders`.

### Task 4: Chaos script

**Explain first:** what each scenario imitates in real life; why a clean Redis restart would prove little; why the script fails if it kills too late.

**Interfaces:**
- Consumes: `seatrush_drift_found`, `seatrush_reconciler_run_seconds_count`.
- Produces:
  - `scripts/lib.sh`, sourced by both scripts: `fail`, `field`, `set_decline_rate`, `admit`, `hold`, `wait_for_status` and the three URLs, moved unchanged from `saga-smoke.sh`. Each script sets `EVENT`.
  - `bash scripts/chaos.sh [booking|declines|redis]`; without an argument, all three in that order. Exits non-zero on the first failure.

**Shared checks in `chaos.sh`:**
- `wait_for_no_drift`: waits for two more finished runs, then needs every `seatrush_drift_found` to be 0. Fails after 120s and prints the counts. It also runs before each scenario, so old drift isn't blamed on it.
- After each scenario: `doubleHeld` is 0 in `/stats`.
- On exit, always: decline rate back to 0, and booking-service and Redis started.

- [ ] **Step 1:** Move the helpers to `lib.sh`. Run `bash scripts/saga-smoke.sh` → passes as before.
- [ ] **Step 2:** `booking`: hold 50 seats for 50 users, `docker compose kill booking-service`, then count orders per status in MySQL. If 50 are already CONFIRMED, fail with "killed too late, proved nothing". Start it → all 50 CONFIRMED and `sold` is 50. Print the seconds from the start command to the last CONFIRMED.
- [ ] **Step 3:** `declines`: decline rate 0.3, 50 orders → every one CONFIRMED or DECLINED, at least one of each, `sold` equals the CONFIRMED count, and another buyer can hold one declined seat.
- [ ] **Step 4:** `redis`: seed 21 seats.
  1. 10 orders → CONFIRMED. Stop booking-service. Hold 10 more.
  2. `docker compose kill redis`, then `docker compose up -d --no-deps --force-recreate --renew-anon-volumes --wait redis`. The volume mounted at `/data` (`docker inspect`) must have a different name than before, otherwise fail with "Redis kept its data". Don't check the keys: the reconciler may already be restoring them.
  3. Admit a new buyer, then try the free seat once per second until it is held. Print the seconds since Redis was ready.
  4. Two other buyers get 409 for a sold and a held seat.
  5. Start booking-service → the 10 held orders and the order from step 3 become CONFIRMED, and `sold` is 21.
- [ ] **Step 5:** Prove the script can fail: set `SEATRUSH_SWEEP_MS=3600000` on inventory-service in a temporary, uncommitted Compose override → `chaos.sh redis` fails. Remove the override.
- [ ] **Step 6:** Run `bash scripts/chaos.sh` three times on mains power. Record every recovery time in `docs/metrics.md`, including failed runs. Log anything that breaks as a bug, with a regression test.
- [ ] **Step 7:** Add the script to `README.md`, and update `qa.md` and `learnings.md`. Ask to commit: `test: chaos script for three failures`.

### Task 5: Final benchmark and docs

**Explain first:** what this comparison can and can't show (a hold does less work than a purchase, and everything shares one laptop).

- [ ] **Step 1:** Without the monitoring containers, run two warm-ups, then `flash-sale.js` twice each for `SERVICE=baseline` and `SERVICE=inventory`. Needs `sold == 500` and `oversold == 0`, or `held == 500` and `doubleHeld == 0`. Record req/s, 503 share and p99 in `docs/metrics.md`, next to the M3 numbers.
- [ ] **Step 2:** If inventory is clearly slower than in M3, find out whether the reconciler or the metrics cause it before changing anything. Report it either way.
- [ ] **Step 3:** Update `README.md` (M6 is built, new numbers), `docs/architecture.md` (remove "Planned"), `docs/known-limitations.md` (nobody is messaged, slow networks are untested, an order confirmed before the repair is rejected), the module line in `CLAUDE.md`, and one bullet in `resume-bullets.md` using only measured recovery times.
- [ ] **Step 4:** `.\mvnw.cmd -B verify` and `bash scripts/saga-smoke.sh` → pass. Report the counts.
- [ ] **Step 5:** Ask to commit: `chore: record the final benchmark and M6 docs`.
- [ ] **Step 6:** Review the whole branch against the spec, then ask the user about pushing and a pull request. Offer "grill me on the reconciler".
