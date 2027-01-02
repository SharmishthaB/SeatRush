# Sessions (append on "wrap up")

Only the newest entry has full details. Older ones are shortened to what was built; details are in the decisions, bugs, `docs/metrics.md` and git history.

## 2026-11-24 to 2026-11-26: Planning and project setup
- Chose the project, stack and design (decisions 001-006). Wrote the spec, the M1-M2 plan and `CLAUDE.md`.
- Maven parent, `common` module, and MySQL, Redis and Kafka in Docker Compose. Bug 001.

## 2026-12-03: CI and baseline-service
- GitHub Actions, and `baseline-service`, which sells seats with MySQL row locks. Decisions 007-010, bugs 002-004.

## 2026-12-07: Baseline load test
- k6 test and first measurement: 0 oversold, about 1,357 req/s, 53.3% 503s. Decisions 011-012, bug 005.

## 2026-12-07 to 2026-12-24: M3 inventory-service
- Seat holds with a Redis Lua script, and an outbox that sends events to Kafka. Decisions 013-019, bugs 006-015 (most found in an audit).
- Same load as the baseline: 503s fell from 71% to 0%.
- Merged as pull request #1.

## 2026-12-30: M4 booking saga
- `payment-service`, `booking-service`, the final sale, dead-letter topics, and `scripts/saga-smoke.sh`. Decisions 020-024, bugs 016-019. 135 tests.
- Merged as pull request #2.

## 2026-12-31: M5 waiting room
- `waiting-room-service`, a signed admission token that `inventory-service` checks first, rate limits, and a fairness load test. Decisions 025-031, bugs 020-026. 189 tests.
- The goal changed from overload protection to fairness (decision 030). Ten fairness runs: nobody was let in early, and all 99,209 holds without a valid token were refused.
- Merged as pull request #3 (`a8c0239`).

## 2027-01-02: M6 design, reconciler and metrics

### Built
- M6 design and plan, both approved. Decisions 032-034: repair Redis from MySQL, Prometheus and Grafana, a bash chaos script.
- **Task 1, reconciler** (commit `e85386a`): `HoldSweeper` became `Reconciler`. Every 30s it restores sales, live holds and, last, the seat list from MySQL (`restore.lua`). Putting the seat list first on purpose made a test fail, as it should.
- **Task 2, metrics** (commit `feat: publish recovery metrics`): inventory-service and booking-service publish `/actuator/prometheus`.
- Full `verify`: 211 tests pass. No new bugs found.

### Half-done
- Tasks 3-5 are not started: dashboard and cost of a run, chaos script, final benchmark and docs.
- Branch `m6-recovery` is not pushed.
- 63 items in `review-todo.md` are still unticked.

### Open bugs / gotchas
- No known open bugs. Accepted gaps: `docs/known-limitations.md`.
- The reconciler and metrics are tested with Testcontainers only, not yet on the running Compose stack. Recovery time and the cost of a run are not measured.
- Plug in the laptop. On battery at 21% the CPU ran at 1500 of 2600 MHz and the full test run took 11:38. Don't measure like that.
- Running two modules' tests at once made each start much slower, so run them one after another.
- Before measuring, do two warm-ups. Load tests for holds need `--env-file .env`; `queue.js` also needs `RATE_LIMIT_PER_IP=1000000`.
- Don't claim "at most 3s late" or "at most 1,200 entries in 10s" for the waiting room: both limits failed.
- Bug 020 (hang on 1 CPU) is less likely now, not proven gone.
- Small things never fixed: containers run as root, seeding with a too-long event ID returns 500, CI runs twice on pull requests, and an unexpected reply to a payment capture is retried forever (the mock never sends one).

### Next step
- Explain Task 3 (dashboard), wait for questions, and build it. Plan: `docs/superpowers/plans/2027-01-02-seatrush-m6-recovery.md`, built natively, one task at a time.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the M6 plan, then continue with Task 3 using the teaching approach."
