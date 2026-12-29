# SeatRush

A flash-sale ticketing backend whose core promise is: **a seat is never sold twice**, even when thousands of buyers click at once.

> Status: two designs work. The baseline sells seats with MySQL row locks. The second design holds seats in Redis, then sells them through a booking saga with a mock payment. The baseline purchase and the Redis hold are load-tested; the full saga is tested for correctness, not speed.

## Architecture
Built now (details and diagrams: `docs/architecture.md`):
- `baseline-service` (port 8080): sells seats inside a MySQL transaction using `SELECT ... FOR UPDATE` row locks, with idempotency keys and a 4-seats-per-user limit.
- `inventory-service` (port 8081): holds seats for 5 minutes with an atomic Redis Lua script, records each hold and its event in one MySQL transaction (transactional outbox), and relays the events to Kafka. It also makes the final sale, with a MySQL update that only one order can win.
- `booking-service` (port 8082): runs the saga (a chain of steps across services, where early steps can be undone): authorize the payment, sell the seat, then take the money. If the seat is lost, the payment is cancelled.
- `payment-service` (port 8083): a mock payment gateway with a configurable delay and decline rate.

Planned: a waiting room in front, a reconciler that compares Redis with MySQL, and dashboards. Full design: `docs/superpowers/specs/2026-11-24-seatrush-design.md`.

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
4. Start everything: `docker compose up -d --build`, then `docker compose ps` should show mysql, redis and kafka as `healthy` and the four services `Up`. The databases are created only on an empty MySQL volume. If yours is older than `booking-service`, add its database once (your data stays): `docker compose exec mysql bash /docker-entrypoint-initdb.d/02-booking.sh`
5. Try it:
   ```
   curl -X POST "localhost:8080/api/baseline/events/e1/seed?seats=10"          # returns seat ids
   curl -X POST -H "X-User-Id: u1" -H "Idempotency-Key: k1" localhost:8080/api/baseline/events/e1/seats/<seatId>/purchase
   curl localhost:8080/api/baseline/events/e1/stats                             # {"sold":1,"available":9,"oversold":0}
   ```

6. Try the booking saga:
   ```
   curl -X POST "localhost:8081/api/inventory/events/e1/seed?seats=10"        # returns seat ids
   curl -X POST -H "X-User-Id: u1" -H "Idempotency-Key: k2" localhost:8081/api/inventory/events/e1/seats/<seatId>/hold
   curl -H "X-User-Id: u1" localhost:8082/api/bookings/<orderRef>              # CONFIRMED after a few seconds
   ```

## API (baseline)
| Request | Result |
|---|---|
| `POST /api/baseline/events/{eventId}/seats/{seatId}/purchase` with headers `X-User-Id`, `Idempotency-Key` | 200 sold · 409 `SEAT_TAKEN` / `LIMIT_EXCEEDED` · 404 unknown seat · 400 missing header · 422 key reused for a different request · 503 database busy |
| `POST /api/baseline/events/{eventId}/seed?seats=N` | creates N seats (not available in the `prod` profile) |
| `GET /api/baseline/events/{eventId}/stats` | `sold`, `available`, `oversold` (must be 0) |

## API (inventory)
| Request | Result |
|---|---|
| `POST /api/inventory/events/{eventId}/seats/{seatId}/hold` with headers `X-User-Id`, `Idempotency-Key` | 200 held, 409 `TAKEN` / `LIMIT_EXCEEDED` / `IN_PROGRESS`, 404 unknown seat, 400 missing or invalid input, 422 key reused for a different request, 503 database busy |
| `POST /api/inventory/events/{eventId}/seed?seats=N` | creates N seats (not available in the `prod` profile) |
| `GET /api/inventory/events/{eventId}/stats` | `held` (Redis, includes sold seats), `sold`, `holdRows` (MySQL), `doubleHeld` (must be 0); not available in the `prod` profile |

## API (booking)
| Request | Result |
|---|---|
| `GET /api/bookings/{orderRef}` with header `X-User-Id` | 200 with `status`; 404 unknown order, another user's order, or not created yet (it appears shortly after the hold); 400 missing header |

Status: `AUTHORIZING`, `CONFIRMING`, `CAPTURING` and `CANCELLING` are in progress. `CONFIRMED`, `DECLINED`, `CANCELLED` and `CAPTURE_FAILED` (needs a person) are final.

## Run tests
`.\mvnw.cmd verify` (Windows) or `./mvnw verify`. Runs unit tests and the `*IT` integration tests; Docker must be running (Testcontainers starts MySQL, Redis and Kafka).

End-to-end: with the Compose stack running, `bash scripts/saga-smoke.sh` checks one paid order and one declined order. It restarts payment-service.

CI: GitHub Actions (`.github/workflows/ci.yml`) runs `./mvnw -B verify`, builds the four Docker images, then boots the whole Compose stack from scratch and runs the saga check, on every push and pull request.

## Load test
k6 (Docker) flash-sale script: see `loadtest/README.md`. Same load on both services, one laptop, 2026-12-24, two runs each:

| | MySQL locks (purchase) | Redis claim (hold) |
|---|---|---|
| Seats sold or held twice | 0 | 0 |
| 503 responses | 71% | 0% |
| p99 latency | 3.79s / 4.45s | 477ms / 294ms |

A hold does less work than a purchase, so read this as "how each design handles the rush for seats". Full numbers and caveats: `docs/metrics.md`.

## Project log
Decisions, bugs and learnings are recorded in `docs/devlog/` (index: `docs/devlog/README.md`).
