# Sessions (append on "wrap up")

## 2026-11-24 to 2026-11-26: Planning + Task 1

### Built
- Chose the project and design (decisions 001-005): SeatRush flash-sale ticketing; Redis claim + Kafka saga with a MySQL-lock baseline; Java 25 + Spring Boot 4.
- Wrote the design spec and the M1-M2 plan (`docs/superpowers/specs/`, `docs/superpowers/plans/`).
- Wrote `CLAUDE.md` (project rules) and `.claude/settings.json` (no Claude attribution in commits/PRs).
- **Task 1 done** (commit `5b0233c`): Maven Wrapper + parent POM (Spring Boot 4.2.0, Java 25), `common` module with sealed `SeatEvent` + 5 records, `docker-compose.yml` (MySQL 8.4, Redis 7.4, Kafka 4.1.0 KRaft) with secrets in a gitignored `.env`. Tests: `.\mvnw.cmd -pl common test`, 2 run, 0 failures. All three containers came up healthy.
- Decision 006 (Maven + wrapper); bug 001 (JAVA_HOME pointed to a deleted JDK 17, fixed at system level).

### Half-done
- Nothing in progress. Plan Tasks 2-4 not started.

### Open bugs / gotchas
- None open. Restart terminals so they pick up the fixed `JAVA_HOME`; check with `.\mvnw.cmd -v`.
- Docker Desktop must be running before `docker compose up -d`.

### Next step
- **Task 2: CI pipeline** (`.github/workflows/ci.yml`), per the plan. Note: the repo has no GitHub remote yet; CI only runs after the user creates one and pushes (ask first).
- Then Task 3 (baseline purchase service). Before it, ask the user to choose: database migrations (Flyway vs alternatives) and test database (Testcontainers vs alternatives). Before Task 4: load-test tool (k6 vs alternatives; k6 is not installed).
- Working style the user chose: build one task at a time, teach in plain language before each piece, pause for questions, commit only when asked.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the current plan, then start Task 2 with the teaching approach."

## 2026-12-03: Tasks 2 and 3

### Built
- **Task 2 done**: `.github/workflows/ci.yml` (checkout@v6, setup-java@v5 Temurin 25 with Maven cache, `./mvnw -B verify`, then `docker build` of baseline-service). Bug 002: `mvnw` lacked the executable bit (committed from Windows); fixed with `git update-index --chmod=+x`. Repo pushed to GitHub (`SharmishthaB/SeatRush`, public, branch renamed to `main`); first CI run green (21s).
- **Task 3 done** (commit `ea01ad9`, pushed; CI green in 1m7s incl. Testcontainers and Docker build): `baseline-service`, a Spring Boot app selling seats with MySQL row locks. Flyway `V1__init.sql` (`seat`, `purchase`, `user_event_quota`); `PurchaseService` runs one READ COMMITTED transaction: idempotency lookup → lock quota row → lock seat row → decide. 422 for a key reused with a different request; 503 when no DB connection is free within 2s. Dockerfile + compose service on port 8080.
- Tests: `./mvnw -B verify`: common 2/2, baseline-service 7/7 (Testcontainers MySQL 8.4), green on 5 consecutive runs. Manual smoke test against the container: buy 200, retry 200 (same body), second buyer 409, `oversold: 0`.
- Decisions: 007 Flyway, 008 Testcontainers, 009 quota-row lock (fixes a race in the plan's per-user limit), 010 reject reused idempotency keys (422).
- Bugs: 003 concurrency test `ConnectException` (suspected TCP accept-queue overflow; capped test at 200 in flight), 004 shared idempotency keys across tests (exposed the key-reuse gap → decision 010).
- Docs: README (run steps, API table), new `docs/architecture.md` (Mermaid), `docs/known-limitations.md`, `docs/interview/resume-bullets.md`, CLAUDE.md commands updated to `verify`.

### Half-done
- Nothing in progress. Plan Task 4 not started.

### Open bugs / gotchas
- None open. Bug 003's root cause is "Suspected", not proven.
- Docker Desktop must be running for `./mvnw verify` (Testcontainers) and for compose.
- Build the jar (`./mvnw package -DskipTests`) before `docker compose up -d --build`; the Dockerfile copies `target/*.jar`.
- Python/tools on Windows may write CRLF; `.gitattributes` normalizes to LF on commit (checked with `git ls-files --eol`).

### Next step
- **Task 4: load test + ADR.** First research load-test tools (k6 vs alternatives; k6 not installed) and let the user choose; log the decision. Then measure the baseline and record results with machine details in `docs/metrics.md`. Update the resume bullet only with measured numbers.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the current plan, then start Task 4 with the teaching approach."

## 2026-12-07: Task 4 (load test + baseline ADR)

### Built
- Decision 011: k6, run from the `grafana/k6` Docker image (open arrival-rate model, no build changes).
- `loadtest/flash-sale.js` + `loadtest/README.md`: seeds 500 seats on a fresh event, ramps to a 5,000 req/s target over 60s, unique user + idempotency key per request; teardown requires `oversold == 0` and exactly 500 sold, else k6 exits non-zero.
- Measured baseline in `docs/metrics.md` (run 2): oversold 0, ~1,357 req/s achieved, p50 2.04s, p99 2.64s, 53.3% 503s; 64,842 dropped iterations (target not reached, VU cap). Runs varied (run 1: 70.8% 503s).
- Decision 012: pessimistic MySQL locks kept as the measured baseline (ADR). Suspected bottleneck: 20-connection Hikari pool (not proven).
- Bug 005: load test only guarded oversell, so a broken service could pass; now requires exactly 500 sold. Verified both ways (normal run exit 0; `PEAK_RATE=5` run sold 129, exit 99).
- Commits `ce66f2f` (perf: baseline results and ADR), `e741bae` (test: stricter check). Docs: README, known-limitations, resume bullet (Verified), qa.md, learnings, CLAUDE.md load-test command.
- Tooling: ponytail plugin installed; its status-line badge configured in `~/.claude/settings.json`.

### Half-done
- Nothing in progress. Plan M1-M2 (Tasks 1-4) complete.

### Open bugs / gotchas
- None open. Bottleneck cause is "Suspected"; proving it needs Hikari pool metrics.
- `README.md` has a few garbled characters (`�`) in the API table; not fixed (user not yet asked).
- Load generator and service share one 4-CPU Docker VM; numbers are a rough single-machine baseline.
- Compose stack may still be running: `docker compose down` to stop.

### Next step
- Write the M3 plan (Redis Lua claim + outbox), per the spec. Ask the user before new choices (e.g. Redis client, outbox approach). Compare M3 against `docs/metrics.md` using the same script and machine.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the spec, then plan M3 with the teaching approach."

## 2026-12-07 (later): M3 plan + Tasks 1-3 (inventory-service)

### Built
- **M3 plan** `docs/superpowers/plans/2026-12-07-seatrush-m3-inventory-redis-outbox.md`, revised after two reviews (IN_PROGRESS reply, same-key race handling, EXPIRED replays, `.sh` DB init, batch/timeout settings).
- Decisions 013 (Redis first, compensate on MySQL failure, TTL backstop), 014 (Spring Data Redis + Spring Kafka), 015 (@Scheduled polling outbox), 016 (key per held seat, per-user sorted set; corrected: Redis 7.4 does have `HEXPIRE`).
- **Task 1**: new module `inventory-service` (port 8081). `claim.lua` / `release.lua`, `RedisInventory`. 1,000 parallel claims on 100 seats → exactly 100 holds.
- **Task 2**: `POST /api/inventory/events/{eventId}/seats/{seatId}/hold`. `HoldService` (idempotency lookup → Redis claim → `HoldStore` writes hold + outbox row in one transaction → release on failure), 409 TAKEN/LIMIT_EXCEEDED/IN_PROGRESS, 422 key reuse, 400 on blank/too-long input. Seed + stats in `SeedController` (off in `prod`). Flyway `V1__init.sql` (seat, hold, outbox).
- **Task 3**: `OutboxRelay` (@Scheduled 1s, batch 100, `FOR UPDATE SKIP LOCKED`, sends batch then waits 2s, stops at first synchronous send failure), topic `seat-events` (3 partitions, key = eventId), `max.block.ms: 2000`.
- Tests: `.\mvnw.cmd -B -pl inventory-service -am verify` → RedisInventoryIT 8/8, HoldApiIT 13/13, OutboxRelayIT 3/3. Key tests were checked by breaking the code on purpose and watching them fail.
- Bugs: 006 (replay `expiresAt` differed by microseconds; truncate to ms), 007 (Boot 4 needs `spring-boot-starter-kafka`, not bare `spring-kafka`). Learnings and qa.md updated.

### Half-done
- All work is **uncommitted** on branch `m3-inventory` (user's own `CLAUDE.md` / `loadtest/README.md` edits are also uncommitted).
- **Task 4 not started**: compose + Dockerfile + `docker/mysql-init/01-inventory.sh`, CI build step, k6 `SERVICE=baseline|inventory` switch, baseline re-run, two inventory runs → `docs/metrics.md`, README / architecture / known-limitations / resume bullet.

### Open bugs / gotchas
- `docker-compose.yml` Kafka advertises `localhost:9092`; containers can't reach it. Task 4 needs a second internal listener (e.g. `kafka:19092`).
- Creating `seatrush_inventory` needs an empty MySQL volume: `docker compose down -v` (deletes M2 load-test data; results are already in `docs/metrics.md`). Ask the user before running it.
- Not checked: how Hibernate stores `Instant` (UTC assumed by `countDoubleHeldSeats`'s `NOW(3)`); verify against the compose stack.
- Relay can reorder events after a partial failure (fine for SeatHeld only; revisit in M4).
- Every hold request does one MySQL idempotency read; measure its effect in Task 4.
- `CLAUDE.md` "Current plan" still points to the M1-M2 plan (not edited: user has uncommitted changes there).
- Baseline module not re-run this session (code unchanged).

### Next step
- Ask whether to commit Tasks 1-3 (suggested: `feat: inventory-service with Redis Lua seat claim`, `feat: hold API with transactional outbox and compensation`, `feat: polling outbox relay to Kafka`, `docs: M3 plan and decisions 013-016`).
- Then Task 4, after the user OKs `docker compose down -v`.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the M3 plan, then start Task 4 with the teaching approach."

## 2026-12-24: M3 Task 4 + audit fixes

### Built
- **M3 Tasks 1-3** were already committed before this session (`218e686` to `a9b81bb`).
- **Task 4** (`75b02de`, `a48f874`, `1d5d12f`): `inventory-service` runs in Compose with its own database `seatrush_inventory`. Second Kafka listener `kafka:19092` for containers (decision 017). CI builds both images and boots the stack from an empty volume. `loadtest/flash-sale.js` takes `SERVICE=baseline|inventory`.
- **Measured** (`docs/metrics.md`, two runs each, same load and laptop): 503s 71% → 0%, p99 3.79s / 4.45s → 477ms / 294ms, no seat sold or held twice. The baseline completes a purchase; inventory only holds a seat. Maximum throughput: not measured.
- **Bug 008**: the MySQL healthcheck passed during first-boot setup, so the baseline crashed; it now pings 127.0.0.1.
- **Whole-repo audit**, 11 findings, all fixed:
  - Bug 009 / decision 018: a lost commit reply could double-hold a seat. The seat is now freed only when the save certainly didn't happen; otherwise the 5-minute TTL frees it (replaces part of 013).
  - Bug 010: a slow Kafka blocked new holds for about 14.6s (gap locks + 2s wait per row); now under 0.1s in the same experiment.
  - Bug 011: a frozen Redis meant 60s and a 500; now 2s and a 503.
  - Bugs 012-015: ambiguous order refs, baseline 500 on long input, IDs ignoring case (Flyway `V2` in both services), slow outbox drain.
  - Decision 019: event type sent as the Kafka header `eventType`. Compose ports bound to 127.0.0.1. `SeatEventTest` deleted (it only tested itself).
- Tests: `.\mvnw.cmd verify` → baseline-service 9/9, inventory-service 31/31. `common` has no tests now.
- `CLAUDE.md` updated and trimmed (`14d258b`). New rule: no `docs:` commits.

### Half-done
- Nothing in progress. M3 is complete on branch `m3-inventory`, but **not pushed or merged**.

### Open bugs / gotchas
- No known open bugs.
- The CI "Smoke test the Compose stack" step has never run on GitHub; it first runs on push.
- Four unpushed commits still use `docs:` (`a9b81bb`, `1d5d12f`, `0606ab6`, `f01ce69`). The user left them for now; renaming is easiest before pushing.
- After an unclear MySQL error, a seat can stay blocked for up to 5 minutes (accepted in decision 018).
- Single load runs vary a lot (p99 100ms and 344ms in the two post-fix checks). Quote the two-run table instead.
- The baseline was not re-run at full load after its fixes (long-input checks, case-sensitive IDs).
- Small audit items not done: containers run as root, CI runs twice on pull requests, seeding with a too-long event ID returns 500, seeding does one extra read per seat.
- `README.md` still has a few garbled characters in the baseline API table.
- The Compose stack was left running: `docker compose down` stops it and keeps the data.

### Next step
- Ask whether to push `m3-inventory`, check that CI is green, then merge to `main`.
- Then write the M4 plan (booking saga, mock payment, compensation, dead-letter topic), per the spec. Consumers must deduplicate (delivery is at-least-once) and read the `eventType` header. Ask the user before new choices.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the spec, then plan M4 with the teaching approach."

## 2026-12-24 (later): M3 pushed and merged

### Built
- Pushed `m3-inventory`, opened pull request #1, and the user merged it to `main` (`98d1eb2`, merge commit, history kept).
- CI passed on the branch in 3m3s: 40 tests, plus the first run on GitHub of the "Smoke test the Compose stack" step. This closes the "not pushed" and "never run on GitHub" notes in the entry above.

### Half-done
- Nothing in progress. The next M3 follow-ups are only the small items listed in the entry above.

### Open bugs / gotchas
- No known open bugs. The other gotchas in the entry above still apply.
- The four older `docs:` commits are now in `main`; leave them, because renaming would rewrite pushed history.
- Local branch `m3-inventory` is fully merged and can be deleted.

### Next step
- Write the M4 plan (booking saga, mock payment, compensation, dead-letter topic) on a new branch. Consumers must deduplicate and read the `eventType` header. Ask the user before new choices.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the spec, then plan M4 with the teaching approach."
