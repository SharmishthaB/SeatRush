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

## M5 premise check: where do holds break? (not usable as a baseline)

**The laptop was on battery during the last run, so don't compare these numbers with M3.** Repeated on mains power in the next section.

- **Date:** 2026-12-31
- **Command:** `docker run --rm --name k6probe --network seatrush_default -e SERVICE=inventory -e PEAK_RATE=<rate> -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet /scripts/flash-sale.js`
- **Machine:** same laptop, Docker version and VM size (4 CPUs) as the M2 section. Checked during run 4: battery discharging at 28%, CPU at about 53% of its rated speed. Power state was not checked during runs 1-3.
- **System under test:** the existing M4 images, one instance each. Everything ran in Docker except baseline-service, which was stopped. Run 1 was on a freshly started JVM.

| Run | Peak rate asked for | Requests completed | Average req/s | 200 / 409 / 503 | p50 | p99 | Dropped iterations |
|---|---|---|---|---|---|---|---|
| 1 | 5,000 | 42,990 | 643 | 500 / 33,521 / 8,967 | 3.38s | 27.56s | 106,982 |
| 2 | 10,000 | 68,743 | 1,065 | 500 / 64,668 / 3,573 | 1.37s | 4.93s | 230,773 |
| 3 | 20,000 | 68,757 | 1,095 | 500 / 63,379 / 4,876 | 1.11s | 4.32s | 435,836 |
| 4 | 5,000 | 64,435 | 1,024 | 500 / 60,532 / 3,401 | 646ms | 3.96s | 79,221 |

Every run held exactly 500 seats, with doubleHeld 0. The 2 extra requests per run are the seeding and stats calls.

- **Seen in the log:** 503s from requests that waited over 2s for one of the 20 MySQL connections (one line shows 847 waiting). Some Redis commands also passed their 2s timeout. The split between the two was not counted per request.
- **Suspected, not proven:** the slowdown against M3 (0% 503s at the same peak rate) comes from battery power. The mains runs below had no 503s at the same rate, so M4's code is not the cause. Other apps were also closed before those runs, so battery alone is not proven.

## M5 premise check, repeated on mains power

- **Date:** 2026-12-31, 5 runs, one after another
- **Command, machine, system under test:** as in the section above, but on mains power (battery at 26-36% and charging) with heavy apps closed. CPU speed during the runs: 69-90% of rated. Runs 1 and 5 started on a fresh JVM.
- **Run 5 only:** `docker update --cpus 1` on inventory-service, then a container restart. The limit was removed afterwards.

| Run | Peak rate asked for | Inventory CPUs | Requests completed | Average req/s | 200 / 409 / 503 / other | p50 | p99 | Dropped iterations |
|---|---|---|---|---|---|---|---|---|
| 1 | 5,000 | no limit (VM has 4) | 147,683 | 2,407 | 500 / 147,181 / 0 / 0 | 9ms | 638ms | 2,290 |
| 2 | 10,000 | no limit | 222,362 | 3,669 | 500 / 221,860 / 0 / 0 | 53ms | 1.08s | 75,232 |
| 3 | 10,000 | no limit | 213,889 | 3,528 | 500 / 213,387 / 0 / 0 | 67ms | 862ms | 85,337 |
| 4 | 20,000 | no limit | 174,162 | 2,818 | 500 / 170,680 / 2,980 / 0 | 183ms | 4.45s | 405,731 |
| 5 | 5,000 | 1 | 26,591 | 376 | 481 / 13,125 / 12,944 / 39 | 9.06s | 22.28s | 123,383 |

- **No seat was held twice** in any run (doubleHeld 0).
- **Without a CPU limit, k6 gets in the way.** It used about 0.9-1.5 of the VM's 4 CPUs in runs 2-4, so run 4's 503s can't be blamed on inventory-service alone.
- **Run 5 mixes two causes: 1 CPU and a cold start.** The container had just restarted. The next section shows that a warm service on 1 CPU copes with much more.
- **With 1 CPU, inventory-service is the bottleneck.** It sat at 96-101% of its CPU. k6 exited 99, because 19 of the 500 seats were held in Redis with no hold row in MySQL. They were still missing about 17s after the last row was saved, so nobody could buy them until the 5-minute TTL. Suspected cause: the 2s Redis timeout, where Redis makes the claim but the reply comes too late.
- 503 reasons in run 5's log: 10,694 waiting for a MySQL connection, 2,250 Redis timeouts.
- One run each, except the 10,000 rate.

## M5 Task 1: does a one-try crowd overload holds?

**No, not once the service is warm.** The planned "before" load is too light.

- **Date:** 2026-12-31, 9 runs, one after another
- **Command:** `docker run --rm --name k6probe --network seatrush_default -e BUYERS=<n> -e ARRIVAL_SECONDS=<s> -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet /scripts/crowd.js`
- **Load:** buyers arrive at a constant rate; each tries one hold on a random seat out of 500.
- **System under test:** M4 images, inventory-service limited to 1 CPU with `loadtest/limits.yml`. It was started fresh before the warm-up and not restarted between runs.
- **Machine:** same laptop, Docker version and VM as the M2 section, on mains power (56-60%, charging). CPU speed was 53-86% of rated when checked. Free RAM fell to about 0.8-1.2 GB, which may have affected some runs.

| Order | Buyers / arrival time | 200 / 409 / 503 | Hold p50 | Hold p99 | Last successful hold |
|---|---|---|---|---|---|
| 1 (warm-up) | 1,000 / 10s | 438 / 564 / 0 | 1.14s | 3.81s | 10.2s |
| 2 | 5,000 / 10s | 500 / 3,012 / 1,489 | 3.73s | 6.71s | 12.8s |
| 3 | 5,000 / 10s | 500 / 4,500 / 0 | 765ms | 2.30s | 7.1s |
| 4 | 5,000 / 10s | 500 / 4,501 / 0 | 36ms | 237ms | 8.1s |
| 5 | 5,000 / 5s | 500 / 4,501 / 0 | 688ms | 1.45s | 5.1s |
| 6 | 5,000 / 5s | 500 / 4,436 / 0 | 76ms | 335ms | 2.8s |
| 7 | 5,000 / 5s | 500 / 4,500 / 0 | 2.21s | 3.25s | 8.1s |
| 8 | 10,000 / 10s | 500 / 9,388 / 0 | 6.29s | 8.78s | 3.5s |
| 9 | 10,000 / 10s | 500 / 9,501 / 0 | 156ms | 1.81s | 5.0s |

- doubleHeld was 0 and no seat was stranded in any run.
- Only run 2 returned 503s. The same load got faster from run 2 to run 4. Suspected cause: the JVM compiling its code after the start.
- Runs 5-9 swing a lot (p99 335ms to 8.78s). Cause not found.
- Run 8 reached k6's limit of 5,000 requests in flight and dropped 113 buyers. Run 6 completed 4,936 buyers with no dropped-buyer count reported; reason not checked.
- Run 1 sent only 1,002 requests for 500 random seats, so 62 seats got no buyer.

## M5 Task 1: buyers who retry (stopped by a hang, no usable result)

- **Date:** 2026-12-31
- **Command:** as in the section above, without `ARRIVAL_SECONDS` and `BUYERS`: 5,000 buyers in 10s, each trying up to 10 random seats, 1s apart. Same machine and 1 CPU limit, on mains power, about 2.6 GB RAM free.
- **Plan:** two discarded warm-ups, then three measured runs. Only the first warm-up ran, on a freshly started service: 46,526 holds tried, 401 / 24,226 / 17,470 / 4,429 for 200 / 409 / 503 / other. 4,110 buyers got no seat.
- **Then inventory-service stopped answering and did not recover** in the 7 minutes before it was stopped. The other four runs failed in setup. Its last log line was 91s after the start, during the first run.
- **State while hung:** 0.2% CPU, no OutOfMemoryError, all 20 MySQL connections marked in use but idle in MySQL.
- **Cause (from thread dumps 36s apart):** both threads that run virtual threads were stuck in the same place: loading a class while waiting for the lock on the app's jar file. The thread holding that lock isn't in the dump. Suspected: it is a virtual thread waiting for one of those two to become free, which is a deadlock.

## Bug 020: cold-start crowd, before and after 16 carriers

- **Date:** 2026-12-31. Same machine, crowd (5,000 buyers in 10s, up to 10 tries) and 1 CPU limit as the section above; mains power.
- **Method:** a one-off script (not in the repository) restarts inventory-service, runs `crowd.js`, stops k6 after about 90s, waits 10s, then calls the stats endpoint three times.

| Run | Answers afterwards | 200 / 409 / 503 | Hold p50 / p99 | Stranded seats |
|---|---|---|---|---|
| Old setting 1 | yes | 310 / 29,279 / 17,906 | 5.18s / 17.07s | 190 |
| Old setting 2 | yes | 469 / 34,815 / 11,031 | 4.88s / 22.07s | 31 |
| Old setting 3 | **no, hung** | no result | no result | not measured |
| 16 carriers 1 | yes | 430 / 41,167 / 2,058 | 1.10s / 44.29s | 70 |
| 16 carriers 2 | yes | 500 / 40,126 / 2,241 | 1.19s / 45.78s | 0 |
| 16 carriers 3 | yes | 500 / 41,494 / 2,255 | 1.09s / 46.58s | 0 |

- The hung run had the same two threads waiting for the jar file's lock as the first hang.
- With 16 carriers there were fewer 503s but a longer worst case (p99). All three of those runs were cut off at 90s, so their counts are incomplete.
- Three runs per setting are too few to prove the hang is gone. These are cold-start numbers, not the M5 "before" result.

## M5 Task 1: overload check after the audit fixes (failed)

**A warm inventory-service on 1 CPU is not overloaded by 5,000 retrying buyers.** The check needed at least 10% 503s or a p99 over 2s in all three measured runs. None had either.

- **Date:** 2026-12-31
- **Command:** `docker run --rm --name k6probe --network seatrush_default -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet /scripts/crowd.js` (5,000 buyers in 10s, up to 10 tries each, 1s apart)
- **System under test:** uncommitted code on `m5-waiting-room` with the fixes for bugs 020-024; inventory-service limited to 1 CPU; baseline-service stopped.
- **Machine:** same laptop, Docker version and VM as the M2 section, mains power, CPU speed 75-85% of rated. Free RAM was only 0.4-0.6 GB from the second run on.

| Run | 200 / 409 / 503 | Average req/s | Hold p50 | Hold p99 | Stranded |
|---|---|---|---|---|---|
| Warm-up 1 (after a cold start and a smoke test) | 500 / 44,423 / 1,485 | 767 | 282ms | 30.05s | 0 |
| Warm-up 2 | 500 / 45,068 / 22 | 1,328 | 272ms | 7.85s | 0 |
| Measured 1 | 500 / 45,036 / 0 | 2,071 | 71ms | 503ms | 0 |
| Measured 2 | 500 / 45,048 / 0 | 2,096 | 48ms | 739ms | 0 |
| Measured 3 | 500 / 45,058 / 0 | 2,213 | 47ms | 368ms | 0 |

- doubleHeld was 0 in every run, and all 500 seats were held within about 4s in the measured runs.
- **The effect of the bug 021 fix alone is not measured.** This crowd was never run against the old code on a warm service.
