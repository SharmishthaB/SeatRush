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

### Built
- `waiting-room-service`, a signed admission token that `inventory-service` checks first, rate limits, and a fairness load test. Decisions 025-031.
- The goal changed from overload protection to fairness, because the tests showed no overload to prevent (decision 030).
- Bugs 020-026 fixed. 189 tests pass, and so does the saga smoke test, locally and on GitHub.
- Ten fairness runs: nobody was let in early, and all 99,209 holds without a valid token were refused.
- Merged as pull request #3 (`a8c0239`).

### Half-done
- Nothing. 55 items in `review-todo.md` are still unticked.

### Open bugs / gotchas
- No known open bugs. Accepted gaps: `docs/known-limitations.md`.
- Don't claim "at most 3s late" or "at most 1,200 entries in 10s": both limits failed.
- Bug 020 (hang on 1 CPU) is less likely now, not proven gone.
- Before measuring, do two warm-ups. Load tests for holds need `--env-file .env`; `queue.js` also needs `RATE_LIMIT_PER_IP=1000000`.
- The final review was done by the session that wrote the code. Two copies of the waiting room are untested.
- Small things never fixed: containers run as root, seeding with a too-long event ID returns 500, CI runs twice on pull requests, and an unexpected reply to a payment capture is retried forever (the mock never sends one).

### Next step
- Plan M6 (reconciler, chaos tests, dashboards) on a new branch. `HoldSweeper` already does a small part of the reconciler. Ask the user before new choices.

### How to resume in a new session
Say: "Read CLAUDE.md, docs/devlog/sessions.md and the spec, then plan M6 with the teaching approach."
