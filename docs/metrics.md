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

## M5 Task 5: waiting room fairness (one of the five original claims failed)

**Nobody got in early, refreshing didn't change anyone's place, and nobody held a seat without queueing. But a few buyers noticed their turn more than 3s late, which was our limit.**

- **Date:** 2026-12-31
- **Command:** `docker run --rm --name k6probe --network seatrush_default --env-file .env -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet /scripts/queue.js` (5,000 buyers join within 10s, 2% of them ask every 0.2s instead of every 2s, plus 200 queue-jumpers per second; 100 admitted per second)
- **System under test:** commit `848567a` plus the uncommitted load test scripts; no CPU limits; `RATE_LIMIT_PER_IP=1000000`; baseline-service stopped.
- **Machine:** same laptop, Docker version and VM as the M2 section, mains power, CPU speed 62-83% of rated, free RAM 1.0-2.7 GB.
- **Extra wait** = real wait - place / rate.

| Run | Extra wait, normal: min / p50 / p99 / max | Extra wait, refreshers: min / p50 / max | Most let in within 10s | Queue-jumpers refused | Poll p99 |
|---|---|---|---|---|---|
| Warm-up (cold service) | 14ms / 2.32s / 6.76s / 8.83s | 20ms / 1.16s / 5.96s | 1,423 | 8,456 of 8,456 | 4.56s |
| 1 | 7ms / 1.26s / 2.75s / **3.38s** | 4ms / 204ms / 1.04s | 1,115 | 9,889 of 9,889 | 510ms |
| 2 | 15ms / 1.28s / 2.68s / **3.62s** | 24ms / 249ms / 1.08s | 1,163 | 9,793 of 9,793 | 653ms |
| 3 | 2ms / 1.10s / 2.36s / **4.36s** | -2ms / 151ms / 2.36s | 1,161 | 10,001 of 10,001 | 318ms |
| 4 | 9ms / 1.21s / 2.74s / **3.88s** | 16ms / 191ms / 2.71s | 1,157 | 10,000 of 10,000 | 436ms |
| Warm-up 2 (cold service) | 979ms / 7.54s / 19.00s / 21.36s | 1.03s / 6.83s / 16.02s | 1,713 | 9,428 of 9,428 | 12.17s |
| 5 | 11ms / 1.70s / 4.42s / **5.67s** | 48ms / 795ms / 3.40s | 1,170 | 10,001 of 10,001 | 1.19s |
| Original limit | min above -0.1s, max below 3s | the same | 1,200 | all | - |

- **The failed claim:** in runs 3 and 4, 48 of 10,002 buyers got in more than 3s after their turn (not counted in runs 1 and 2).
- **The queue itself was not late.** Runs 3 and 4 also measured every "wait" answer against the buyer's turn. The latest one was asked for 4ms *before* the turn was due, so nobody was told to wait after their turn.
- **Suspected cause: the busy laptop.** All 48 were let in during the first 9s, while everybody was joining. Around then there were gaps of up to 0.9s without any admission. We did not find out whether k6, Docker or the services paused.
- Runs 1 and 2 used 100 k6 users for the queue-jumpers, which was too few (111 and 208 dropped requests). Runs 3 and 4 used 400 and dropped none.
- In every run all buyers were let in, nobody was rate-limited, all 500 seats were held and doubleHeld was 0.
- **The test can fail:** with `RATE=50` while the service let in 100 per second (1,000 buyers in 2s), extra wait fell to -7.9s.

**After the check was changed (decision 031):** warm-up 2 and run 5 were made with the new check, "nobody is told to wait after their turn", instead of the 3s limit. Both passed it (latest "wait" answer: 67ms and 9ms before the turn). By the old limit both would have failed: 4,381 of 5,000 and 308 of 4,999 buyers were over 3s late.

- **"Pass" means fair, not fast.** After a cold start the service answered correctly but slowly, and buyers got in a median of 7.5s late.
- Run 5 followed one warm-up after a restart of the stack; runs 1-4 came later in one longer session. Suspected: the service was not fully warm yet.

**Restart check:** waiting-room-service restarted about 23s into a run and was away for about 11s. Nobody got in early (minimum -3ms), nobody lost their place, and all 5,001 buyers got in, up to 18.1s late. There were 18,017 failed requests during the gap. Because turns kept passing, **2,405 buyers got in within 10s afterwards**, about twice the normal limit.

### After the audit fix (bug 026), same day

Same command, machine and settings as above. The first measured run with the fix was worse than runs 1-5, so we measured the old waiting room (commit `a5c2e22`) the same way: fresh start, two warm-ups, two measured runs.

| Run | Extra wait, normal: p50 / p99 / max | Most let in within 10s | Queue-jumpers refused | Poll p99 |
|---|---|---|---|---|
| Fixed, after one warm-up | 2.88s / 6.69s / 8.16s | 1,417 | 9,538 of 9,538 | 2.51s |
| Fixed 1 | 1.43s / 4.58s / 5.64s | 1,259 | 9,985 of 9,985 | 1.20s |
| Fixed 2 | 1.72s / 5.22s / 6.56s | 1,185 | 10,000 of 10,000 | 2.19s |
| Old 1 | 1.81s / 4.20s / 6.21s | 1,205 | 10,001 of 10,001 | 1.20s |
| Old 2 | 1.43s / 4.02s / 4.70s | 1,273 | 10,001 of 10,001 | 1.12s |

- **No sign that the fix made it slower.** Two runs each are too few to rule out a small difference.
- **The limit of 1,200 entries in 10s failed in 4 of these 5 runs.** It assumed that buyers notice their turn at most 2s late, and they were later than that. Turns themselves pass at the set rate.
- In every run nobody was early or told to wait after their turn, everyone who joined got in, and doubleHeld was 0.
- k6 started fewer buyers in some runs (4,550-5,003), because the laptop was busy. CPU speed was 64-74% of rated, free RAM 1.3-2.2 GB.
- Warm-ups (discarded): up to 1,674 entries in 10s, and 17 to 122 failed holds in the first run after each start.

## M6: cost of a reconciler run (over the 10s limit)

- **Date:** 2027-01-02
- **Question:** how long does one run take with 10,000 more sold seats? The M6 plan says to stop if a later run takes over 10s.
- **Tool:** a throwaway script that read `seatrush_reconciler_run_seconds_sum` and `_count` twice per second. Runs start every 30s.
- **Dataset:** the database already held 29,749 seats in 73 events, 24,903 of them sold. We seeded one event with 10,000 seats and marked them sold in MySQL only, so 34,903 were sold in total. It was deleted afterwards.
- **Machine:** same laptop, Docker version and VM as the M2 section, mains power, CPU speed 83% of rated, only 0.9 GB RAM free. The whole Compose stack was up, without the monitoring containers and without load.

| Sold seats | Run | Time |
|---|---|---|
| 24,903 | first after a start (also listed 3,131 missing seats) | 17.1s |
| 24,903 | three runs, after one discarded | 9.7s / 14.7s / 8.7s |
| 34,903 | restores 10,000 sales | 9.0s |
| 34,903 | next three | 8.9s / **12.3s** / 8.4s (average 9.9s) |

- **The 10s limit failed**, and it was already exceeded before the 10,000 seats were added.
- **Most of the time is waiting for answers.** In one sampled run with 24,903 sold seats, reading Redis took about 8s, while Redis worked for about 0.1s (`INFO commandstats`: 24,903 `GET`, 24,903 `TTL`, 50 `SCAN`). `RedisInventory.allHolds` sends them one at a time.
- **Times vary too much to say what 10,000 seats add:** the runs with more seats were not slower. Suspected: a busy laptop and a service that was still warming up.
- A run with exactly 10,000 sold seats in total was not measured.

### After reading Redis in batches (decision 035), same day

Same script, database, machine and steps. CPU speed 88% of rated; 2.4 GB RAM free instead of 0.9, so the two measurements are not under identical conditions.

| Sold seats | Run | Before | After |
|---|---|---|---|
| 24,903 | three runs, after one discarded | 9.7s / 14.7s / 8.7s | 0.73s / 0.75s / 0.69s |
| 34,903 | restores 10,000 sales | 9.0s | 3.2s |
| 34,903 | next three | 8.9s / 12.3s / 8.4s (average 9.9s) | 0.89s / 0.99s / 0.87s (average 0.92s) |

- **Passes the 10s limit.** A later run is about 11 times faster.
- Restoring is the slowest part now, because each seat is repaired by its own call.

## M6: recovery from three failures on the running stack

- **Date:** 2027-01-02
- **Command:** `bash scripts/chaos.sh`, three times in a row, after one trial run (shown too)
- **Load:** a new event per scenario, 50 orders placed at once (21 in the Redis scenario). This is a correctness check, not a load test.
- **Machine:** same laptop, Docker version and VM as the M2 section, mains power, 2.6 GB RAM free at the start. The whole Compose stack was up; the monitoring containers ran only in the trial run.

| | Trial | Run 1 | Run 2 | Run 3 |
|---|---|---|---|---|
| booking-service killed: from the start command until all 50 orders were CONFIRMED | 46s | 47s | 47s | 47s |
| 30% of payments declined: CONFIRMED / DECLINED | 31 / 19 | 36 / 14 | 35 / 15 | 39 / 11 |
| Redis emptied: from Redis being ready until a free seat could be held | 17s | 16s | 18s | 18s |

- In every scenario doubleHeld was 0, sold seats matched confirmed orders, and two more reconciler runs ended with no drift. No order was CONFIRMED yet when booking-service was killed.
- **Most of the 46-47s is Kafka waiting for the dead consumer.** In the trial, booking-service was running after about 12s, but got its messages only 27s later. After a normal stop that took 3s. A killed consumer doesn't say goodbye, so Kafka waits for its session timeout (45s by default, counted from its last sign of life).
- **The Redis time depends on when the next run starts, so the 16-18s above is not the worst case.** Runs are 30s apart, and the script always empties Redis at a similar point between two of them. Expect up to about 30s plus the run itself.
- **The script can fail:** with `SEATRUSH_SWEEP_MS=3600000` and its starting check removed, the Redis scenario failed after 120s (last answer: 404).
- The Redis scenario ran once more after a small cleanup in the script (it now deletes the discarded Redis volume): passed, 16s.
- After the fix for bug 027 the Redis scenario passed again, in 19s.

## M6: final benchmark, both designs

- **Date:** 2027-01-02, commit `91b0dc5`
- **Command:** `docker run --rm --network seatrush_default --env-file .env -e SERVICE=<baseline|inventory> -v "<repo>/loadtest:/scripts" grafana/k6 run --quiet --summary-trend-stats 'med,p(95),p(99),max' /scripts/flash-sale.js`
- **Tool, machine, load:** k6 v2.4.0; same laptop, Docker version, VM size and load as the M3 section. Mains power, CPU speed 83-91% of rated and 1.0-1.7 GB RAM free in the middle of the runs. The whole Compose stack was up, without the monitoring containers.
- **Order:** one discarded warm-up per design, then baseline 1, inventory 1, inventory 2, baseline 2, with 25s in between.

| Metric | Baseline 1 | Baseline 2 | Inventory 1 | Inventory 2 |
|---|---|---|---|---|
| Correctness | sold 500, oversold 0 | sold 500, oversold 0 | held 500, doubleHeld 0 | held 500, doubleHeld 0 |
| HTTP requests completed | 84,097 | 80,607 | 149,734 | 149,715 |
| Average req/s | 1,344 | 1,290 | 2,480 | 2,481 |
| 200 / 409 / 503 | 500 / 35,607 / 47,988 | 500 / 34,465 / 45,640 | 500 / 149,232 / 0 | 500 / 149,213 / 0 |
| 503 rate | 57.1% | 56.6% | 0% | 0% |
| Latency p50 | 2.05s | 2.04s | 1.33ms | 1.35ms |
| Latency p95 | 2.46s | 2.64s | 12.2ms | 12.4ms |
| Latency p99 | 2.78s | 2.98s | 42ms | 50ms |
| Dropped iterations (never sent) | 65,867 | 69,361 | 231 | 257 |

- Warm-ups (discarded): baseline p99 5.48s with 76% 503s; inventory p99 51ms. k6 exited 0 in all six runs.
- **Every winning hold became a sale.** The 500 orders of each inventory run, warm-up included, ended CONFIRMED.
- **Inventory is faster than in M3** (p99 294-477ms then). Suspected: since bug 021, buyers of a taken seat are refused by Redis and never reach MySQL. The laptop may also have been quieter: the baseline was faster than in M3 too.
- **The M3 caveats still apply:** a hold does less work than a purchase, and inventory completed about 99.8% of what k6 offered, so its maximum is not measured.
- A reconciler run took about 1.2s on average during the benchmark (17 runs).
