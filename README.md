# SeatRush

A ticketing backend for flash sales. It never sells the same seat twice, even when thousands of people click at once.

I built it two ways to compare them. The first locks rows in MySQL. The second holds seats in Redis, then runs each order through payment and the final sale. Payments are mocked. The MySQL purchase and the Redis hold are load-tested; the full order flow is tested for correctness, and its speed is not measured.

## How it works

- `baseline-service` (8080) sells a seat in one MySQL transaction with `SELECT ... FOR UPDATE`.
- `inventory-service` (8081) holds a seat for 5 minutes with an atomic Redis Lua script. It also makes the final sale, using a MySQL update that only one order can win.
- `booking-service` (8082) runs the saga, a chain of steps where the early ones can be undone: authorize the payment, sell the seat, take the money. If the seat is lost, it cancels the payment.
- `payment-service` (8083) is a mock payment gateway with a configurable delay and decline rate.
- `waiting-room-service` (8084) is the queue in front of the sale. It lets 100 buyers per second in, in the order they arrived, and gives each a signed token. Without one, `inventory-service` refuses to hold a seat.

Inventory and booking talk over Kafka. Each saves its messages in the same MySQL transaction as the data change (a transactional outbox), so a crash can't lose one.

Buyers can take up to 4 seats per event, and requests carry an idempotency key so retries are safe. Diagrams are in [docs/architecture.md](docs/architecture.md), and known gaps in [docs/known-limitations.md](docs/known-limitations.md). A job compares Redis with MySQL every 30 seconds and repairs Redis. A script breaks the running stack on purpose and checks that it recovers.

## Stack

- Java 25 and Spring Boot 4.2: virtual threads handle many waiting requests cheaply.
- MySQL 8.4: row locks and transactions make the final decision on every sale.
- Redis 7.4: turns away most buyers before they compete for MySQL locks.
- Kafka 4.1: keeps messages waiting while a service is down.
- Spring Data JPA and Flyway: table mapping and versioned schema changes.
- Testcontainers: tests run against real MySQL, Redis and Kafka, because the no-double-sale claim depends on real locking.
- Maven Wrapper: everyone builds with the same Maven version.

The reasoning behind each choice is in [docs/devlog/decisions](docs/devlog/decisions).

## Run it

You need JDK 25 and Docker Desktop. On Windows, use `.\mvnw.cmd` instead of `./mvnw`.

1. Copy `.env.example` to `.env`, choose passwords, and set `ADMISSION_SECRET` to at least 32 random characters.
2. Run `./mvnw package -DskipTests`. If it complains about `JAVA_HOME`, see [bug 001](docs/devlog/bugs/001-java-home-points-to-deleted-jdk.md).
3. Run `docker compose up -d --build`.

If your MySQL volume is older than `booking-service`, create its database once. Your data stays:

```
docker compose exec mysql bash /docker-entrypoint-initdb.d/02-booking.sh
```

Then buy a seat:

```
curl -X POST "localhost:8081/api/inventory/events/e1/seed?seats=10"     # returns seat ids
curl -X POST -H "X-User-Id: u1" localhost:8084/api/queue/events/e1/join   # repeat until ADMITTED, then copy the token
curl -X POST -H "X-User-Id: u1" -H "Idempotency-Key: k1" -H "X-Admission-Token: <token>" localhost:8081/api/inventory/events/e1/seats/<seatId>/hold
curl -H "X-User-Id: u1" localhost:8082/api/bookings/<orderRef>          # CONFIRMED after a few seconds
```

## Dashboard

```
docker compose --profile monitoring up -d
```

Then open http://localhost:3000/d/seatrush (no login). It shows differences between Redis and MySQL and their repairs, messages waiting for Kafka, dead letters, unfinished orders, and hold requests. Prometheus collects the numbers every 5 seconds from inventory-service and booking-service. Both containers are optional, to save memory.

## API

Every request needs the header `X-User-Id`. Purchase and hold also need `Idempotency-Key`, and hold needs `X-Admission-Token`.

| Request | Success | Errors |
|---|---|---|
| `POST /api/queue/events/{eventId}/join` | `WAITING` with your place, or `ADMITTED` with a token | 429 `RATE_LIMITED` |
| `GET /api/queue/events/{eventId}/status` | the same, without joining | 404 `NOT_IN_QUEUE`, 429 `RATE_LIMITED` |
| `POST /api/baseline/events/{eventId}/seats/{seatId}/purchase` | seat sold | 409 `SEAT_TAKEN`, `LIMIT_EXCEEDED` |
| `POST /api/inventory/events/{eventId}/seats/{seatId}/hold` | seat held, returns `orderRef` | 403 `ADMISSION_REQUIRED`, 429 `RATE_LIMITED`, 409 `TAKEN`, `LIMIT_EXCEEDED`, `IN_PROGRESS` |
| `GET /api/bookings/{orderRef}` | order status | 404 if unknown, someone else's, or not created yet |

Purchase and hold also return 400 for bad input, 404 for an unknown seat, 422 if a key is reused for a different request, and 503 when a data store is busy or down.

An order ends as `CONFIRMED`, `DECLINED`, `CANCELLED` or `CAPTURE_FAILED` (seat sold but payment not taken, so a person has to look). Any other status means it is still in progress.

For testing, both seat services have `POST .../events/{eventId}/seed?seats=N` and `GET .../events/{eventId}/stats`. In the stats, `oversold` and `doubleHeld` must always be 0. The `prod` profile turns these off, except the baseline stats.

## Tests

`./mvnw verify` runs the unit and integration tests. Docker must be running.

`bash scripts/saga-smoke.sh` checks the running stack: no seat without a token, one paid order and one declined order. It restarts `payment-service`.

GitHub Actions runs both on every push and pull request.

`bash scripts/chaos.sh` breaks the running stack in three ways and checks that it recovers: booking-service is killed mid-order, 30% of payments are declined, and Redis loses all its data. It takes about 5 minutes, runs only locally, and **empties the local Redis**. In four full runs, and two more of the Redis part, no seat was sold or held twice. All orders finished 46-47s after the restart command, and seats could be held again 16-19s after Redis came back.

## Load test

Same k6 load on both designs, two runs each after a warm-up, on one laptop (2027-01-02):

| | MySQL locks (purchase) | Redis (hold) |
|---|---|---|
| Seats sold or held twice | 0 | 0 |
| 503 responses | 57% | 0% |
| p99 latency | 2.78s / 2.98s | 42ms / 50ms |

A hold does less work than a purchase, so this compares how each design copes with the rush, and says nothing about the speed of a full order. The waiting room was tested for fairness with about 5,000 buyers per run. In ten runs nobody got in before their turn, and every attempt to hold a seat without a valid token was refused. Buyers can notice their turn a few seconds late, and later still right after the service starts.

Full numbers are in [docs/metrics.md](docs/metrics.md), and instructions in [loadtest/README.md](loadtest/README.md).

## Project log

Decisions, bugs and lessons are in [docs/devlog](docs/devlog/README.md).
