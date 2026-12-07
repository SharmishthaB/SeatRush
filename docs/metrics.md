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
