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
