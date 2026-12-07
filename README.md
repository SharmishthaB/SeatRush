# SeatRush

A flash-sale ticketing backend whose core promise is: **a seat is never sold twice**, even when thousands of buyers click at once.

> Status: the baseline (Approach A, MySQL row locks) works and is tested for zero oversells. Load numbers: not measured yet. The Redis + Kafka design is not built yet.

## Architecture
Built now: `baseline-service`, one Spring Boot app that sells seats inside a MySQL transaction using `SELECT ... FOR UPDATE` row locks, with idempotency keys and a 4-seats-per-user limit. Details and diagram: `docs/architecture.md`.

Planned: waiting room â†’ Redis atomic seat claim â†’ Kafka-driven booking/payment pipeline â†’ MySQL as the final guard. A simpler MySQL-row-lock version is built first as a measured baseline. Full design: `docs/superpowers/specs/2026-11-24-seatrush-design.md`.

## Tech stack (and why)
- **Java 25 (LTS) + Spring Boot 4.2.0**: current long-term-support Java with records, sealed types and virtual threads; Spring Boot is the industry-standard Java backend framework.
- **Maven via the Maven Wrapper**: simple conventions; the wrapper pins the Maven version so every machine builds the same way.
- **Spring Data JPA + Flyway**: JPA maps seats/purchases to tables; Flyway applies versioned SQL migrations so every database has the same schema.
- **Testcontainers**: integration tests run against a real throwaway MySQL, because the correctness claim depends on real InnoDB locking.
- **MySQL 8.4, Redis 7.4, Apache Kafka 4.1 (KRaft)**: run locally in Docker Compose. Why each is used: see `docs/devlog/decisions/`.

## Setup
Prerequisites: JDK 25 (with `JAVA_HOME` pointing to it) and Docker Desktop.

1. Check Java: `.\mvnw.cmd -v` (Windows) or `./mvnw -v` should show Java 25. If it complains about `JAVA_HOME`, see `docs/devlog/bugs/001-java-home-points-to-deleted-jdk.md`.
2. Create your secrets file: copy `.env.example` to `.env` and choose passwords.
3. Build the jar: `.\mvnw.cmd package -DskipTests` (Windows) or `./mvnw package -DskipTests`.
4. Start everything: `docker compose up -d --build`, then `docker compose ps` should show mysql, redis and kafka as `healthy` and baseline-service `Up`.
5. Try it:
   ```
   curl -X POST "localhost:8080/api/baseline/events/e1/seed?seats=10"          # returns seat ids
   curl -X POST -H "X-User-Id: u1" -H "Idempotency-Key: k1" localhost:8080/api/baseline/events/e1/seats/<seatId>/purchase
   curl localhost:8080/api/baseline/events/e1/stats                             # {"sold":1,"available":9,"oversold":0}
   ```

## API (baseline)
| Request | Result |
|---|---|
| `POST /api/baseline/events/{eventId}/seats/{seatId}/purchase` with headers `X-User-Id`, `Idempotency-Key` | 200 sold · 409 `SEAT_TAKEN` / `LIMIT_EXCEEDED` · 404 unknown seat · 400 missing header · 422 key reused for a different request · 503 database busy |
| `POST /api/baseline/events/{eventId}/seed?seats=N` | creates N seats (not available in the `prod` profile) |
| `GET /api/baseline/events/{eventId}/stats` | `sold`, `available`, `oversold` (must be 0) |

## Run tests
`.\mvnw.cmd verify` (Windows) or `./mvnw verify`. Runs unit tests and the `*IT` integration tests; Docker must be running (Testcontainers starts MySQL).

CI: GitHub Actions (`.github/workflows/ci.yml`) runs `./mvnw -B verify` and builds the Docker image on every push and pull request.

## Load test
k6 (Docker) flash-sale script: see `loadtest/README.md`. Measured results: `docs/metrics.md`.

## Project log
Decisions, bugs and learnings are recorded in `docs/devlog/` (index: `docs/devlog/README.md`).
