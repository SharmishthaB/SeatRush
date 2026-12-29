# Metrics (measured only)

## M2 baseline: MySQL-lock purchase service under flash-sale load

- **Date:** 2026-12-07
- **Command:** `docker run --rm --network resumeproj_default -v "<repo>/loadtest:/scripts" grafana/k6 run /scripts/flash-sale.js` (see `loadtest/README.md`)
- **Tool:** k6 v2.4.0 (`grafana/k6` Docker image)
- **Load:** fresh event, 500 seats; `ramping-arrival-rate` 0 → 5,000 iterations/s over 60s (target, see caveat below); max 5,000 VUs; every request is a unique user + unique idempotency key on a random seat.
- **System under test:** `baseline-service` (commit `ea01ad9` code), Hikari `maximum-pool-size: 20`, `connection-timeout: 2000` ms, virtual threads on; MySQL 8.4; all in Docker Compose.
- **Machine:** Intel Core i5-13500H (12 cores / 16 threads), 15.7 GB RAM, Windows 11 Home; Docker Desktop 29.9.3 (VM: 4 CPUs, 11.7 GiB). k6, the service and MySQL all ran in Docker on the same machine.

### Results (run 2, the recorded run)
| Metric | Value |
|---|---|
| Oversold | **0** (sold 500 of 500; k6 checks 2/2, exit 0) |
| HTTP requests completed | 85,065 in ~63s = **1,357 req/s** |
| 200 sold / 409 taken / 503 busy | 500 / 39,264 / 45,299 |
| 503 rate | **53.3%** of requests |
| Latency, all responses | p50 2.04s, p95 2.47s, p99 2.64s, max 3.43s |
| Latency, 200+409 only | p50 1.95s, p95 2.17s, p99 2.38s |
| Dropped iterations (k6 could not start) | 64,842 |

### Run-to-run variation
Run 1 (same script, ~1 min earlier, no p99 recorded): 82,269 requests (1,301 req/s), 503s 58,242 (70.8%), p50 2.15s, p95 3.03s, oversold 0. One machine, two runs: treat numbers as rough, not precise.

### Caveats
- **The 5,000 req/s target was not reached.** With ~2s responses, 5,000 VUs can sustain only ~2,500 starts/s, so k6 dropped 64,842 iterations ("Insufficient VUs" warning). Achieved load is the 1,357 req/s above.
- Load generator and service shared the same 4-CPU Docker VM.
- **Suspected (not proven) bottleneck:** the 20-connection pool. Median latency sits right at the 2s `connection-timeout` and over half the responses are 503, which fits requests queueing for a connection and timing out. Not confirmed with pool/DB metrics.

## M3: Redis claim (inventory-service) vs MySQL locks (baseline-service)

- **Date:** 2026-12-24
- **Command:** `docker run --rm --network seatrush_default -e SERVICE=<baseline|inventory> -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet /scripts/flash-sale.js`
- **Tool, machine, load:** k6 v2.4.0; same laptop, Docker version and VM size (4 CPUs) and same load as the M2 section above. The ramp offers about 150,000 requests in 60s.
- **System under test:** branch `m3-inventory`, service code at commit `a9b81bb`. Both services use Hikari pool 20 / 2000 ms timeout and virtual threads. The whole Compose stack was up in every run (MySQL, Redis, Kafka, both services).
- **Order:** baseline 1, inventory 1, inventory 2, baseline 2. Run 1 of each service was on a freshly started JVM.

### Results
| Metric | Baseline 1 | Baseline 2 | Inventory 1 | Inventory 2 |
|---|---|---|---|---|
| Correctness | sold 500, oversold 0 | sold 500, oversold 0 | held 500, doubleHeld 0 | held 500, doubleHeld 0 |
| HTTP requests completed | 77,871 | 66,829 | 142,596 | 143,742 |
| Average req/s | 1,219 | 1,048 | 2,322 | 2,378 |
| 200 / 409 / 503 | 500 / 21,961 / 55,408 | 500 / 18,977 / 47,350 | 500 / 142,094 / 0 | 500 / 143,240 / 0 |
| 503 rate | 71.2% | 70.9% | 0% | 0% |
| Latency p50 | 2.15s | 2.19s | 5.88ms | 5.03ms |
| Latency p95 | 3.13s | 4.04s | 226ms | 173ms |
| Latency p99 | 3.79s | 4.45s | 477ms | 294ms |
| Dropped iterations (never sent) | 72,107 | 83,084 | 7,332 | 4,769 |

k6 exited 0 in all four runs. Outbox after the inventory runs: 500 rows per run, 0 unsent, longest created-to-sent delay 5.9s (run 1) and 1.7s (run 2). Kafka held 1,001 messages: 1,000 from these runs and 1 from a manual smoke test, so no duplicates.

### Caveats
- **A hold is not a sale.** The baseline completes a purchase; inventory only reserves a seat (payment is M4). This compares how each design handles seat contention, not full purchase throughput.
- **Inventory's req/s is limited by the test, not shown to be its maximum.** The load averages only about 2,500 req/s, and inventory completed about 95-97% of it. Its maximum: not measured.
- **Almost all inventory requests are losers** (409). They do one MySQL read and one Redis script; only 500 requests per run wrote to MySQL.
- One laptop, two runs each, with k6 sharing the 4 CPUs. Kafka showed 69-82% of one CPU in three of the four mid-run snapshots, including both baseline runs, which don't use it. Cause not investigated.
- Today's baseline was slower than M2's recorded run (1,357 req/s, 53.3% 503s). Suspected: the extra containers now running. Compare inventory with today's baseline.

### Check after fixing bugs 009-011 (2026-12-24)
One inventory run, same command, load and machine, on a freshly rebuilt service: held 500, holdRows 500, doubleHeld 0; 148,965 requests (2,457 req/s average); 500 / 148,463 / 0 for 200 / 409 / 503; p50 1.28ms, p95 28.7ms, p99 99.9ms; 986 dropped iterations; k6 exit 0. This shows the fixes didn't slow the service down. It is faster than the two runs above, but with one run we can't say the fixes are the reason. The table above stays the recorded comparison.

### Check after audit fixes 5-11 (2026-12-24)
One inventory run, same command, load and machine: held 500, holdRows 500, doubleHeld 0; 146,482 requests (2,424 req/s average); 500 / 145,980 / 0 for 200 / 409 / 503; p50 3.2ms, p95 179ms, p99 344ms; 3,417 dropped iterations; k6 exit 0. Latency is slower than the previous check (p99 99.9ms) but within the range of the two recorded M3 runs (294-477ms), so single runs vary a lot. Longest created-to-sent outbox delay: 1.1s (5.9s and 1.7s in the recorded runs).

## M4: booking saga, end-to-end correctness check

Not a speed test. It checks that payments and seats agree when some payments are declined.

- **Date:** 2026-12-30
- **Command:** a one-off bash script (not in the repository): seed 100 seats, set `PAYMENT_DECLINE_RATE=0.3`, send 100 holds for 100 users with `curl`, 10 at a time, then wait until every order is final.
- **Machine:** same laptop, Docker version and VM as the M2 section. The whole Compose stack ran in Docker.
- **System under test:** branch `m4-booking-saga`, service code at commit `871bb41`, one instance of each service, payment delay 100ms.

| Check | Result |
|---|---|
| Holds accepted | 100 of 100 |
| Orders CONFIRMED / DECLINED / CANCELLED / CAPTURE_FAILED | 71 / 29 / 0 / 0 |
| Seats sold | 71 |
| Orders whose status disagrees with the seat's owner | 0 |
| Time from first hold until all orders were final | about 8s (one run, checked once per second) |

Messages in Kafka after all of the day's checks (105 orders): 180 on `seat-events`, 105 on `seat-commands`, 0 on both dead-letter topics, and 0 unsent outbox rows.

**Crash check, same day:** `docker compose kill booking-service` right after a hold (before the order was saved), and again with an order in CONFIRMING. After a restart both orders became CONFIRMED. One run each.

## M4 audit: rows locked by one payment worker (bug 017)

Not a speed test. It counts the rows one worker's claim locks, and what a second worker gets meanwhile.

- **Date:** 2026-12-30
- **Command:** a one-off bash script (not in the repository): run the claim query (limit 50, READ COMMITTED) in an open transaction, count rows in `performance_schema.data_locks`, then run the same query from a second connection.
- **Machine:** same laptop, Docker version and VM as the M2 section. A throwaway `mysql:8.4` container with the booking schema.

| Query | Orders in table / due | Order rows locked | Second worker got |
|---|---|---|---|
| Three statuses (before) | 5,000 / 300 | 300 | 0 |
| Three statuses (before) | 5,000 / 5,000 | 5,000 | 0 |
| One status, without `FORCE INDEX` | 10,000 / 10,000 | 50 | 50 |

One run each. `FORCE INDEX` was added afterwards because the 60-order integration test still failed without it.
