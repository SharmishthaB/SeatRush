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
