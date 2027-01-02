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

## 2027-01-02: M6 recovery, finished

### Built
- **Tasks 1-2, reconciler and metrics:** every 30s Redis is repaired from MySQL, and inventory-service and booking-service publish their numbers.
- **Task 3, dashboard:** Prometheus and Grafana, started with `--profile monitoring`. Measuring the reconciler showed about 10s per run, so it now reads Redis in batches: 0.9s with 34,903 sold seats (decision 035).
- **Task 4, chaos script:** `scripts/chaos.sh`. Redis emptied: a free seat could be held after 16-19s (6 runs). booking-service killed: all 50 orders confirmed after 46-47s (4 runs). No seat was sold or held twice. We kept Kafka's 45s session timeout (decision 036).
- **Task 5, final benchmark:** p99 2.78s / 2.98s for the baseline purchase, 42ms / 50ms for the Redis hold, 0 oversold.
- **Branch review:** found and fixed bug 027 (Redis emptied during a repair) and bug 028 (timing test).
- Decisions 032-036, bugs 027-028. The last full `verify` passed with 212 tests; after the two final fixes, the 162 tests of inventory, booking and the modules they use passed again.
- Merged as pull request #4, with green CI.

### Half-done
- 74 items in `review-todo.md` are still unticked.

### Open bugs / gotchas
- No known open bugs. Accepted gaps: `docs/known-limitations.md`.
- If Redis is emptied again during the run that repairs a first loss, sold seats can be held until the next run. MySQL still refuses a second sale.
- What slowed down the timing test in bug 028 is not proven.
- `scripts/chaos.sh` empties the local Redis, including places in the waiting room.
- The local database holds about 25,000 sold seats from old tests. This affects reconciler measurements.
- One CAPTURE_FAILED order from a load test on 2026-12-31 stays on the dashboard.
- Measure only on mains power with heavy apps closed, after warm-ups, and without the monitoring containers. Load tests for holds need `--env-file .env`; `queue.js` also needs `RATE_LIMIT_PER_IP=1000000`.
- Don't claim "always recovers", that 19s is the worst case, or that Redis "sells faster": a hold does less work than a purchase.
- Don't claim "at most 3s late" or "at most 1,200 entries in 10s" for the waiting room: both limits failed.
- Bug 020 (hang on 1 CPU) is less likely now, not proven gone.
- Small things never fixed: containers run as root, seeding with a too-long event ID returns 500, CI runs twice on pull requests, and an unexpected reply to a payment capture is retried forever (the mock never sends one).

### Next step
- Work through `review-todo.md`, starting with M6, and practise with "grill me on the reconciler".

### How to resume in a new session
Say: "Read CLAUDE.md and docs/devlog/sessions.md, then grill me on the reconciler."
