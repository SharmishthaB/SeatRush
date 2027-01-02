# M6 design: reconciler, dashboards, chaos tests

- Date: 2027-01-02
- Status: Approved on 2027-01-02. The user chose decisions 032-034; items marked "my call" are Claude's proposals
- Builds on `2026-11-24-seatrush-design.md`. Where they differ, this document wins for M6.

## Intent
Show that SeatRush recovers from failures, with measurements. The owner must be able to explain every line in an interview.

**Goals**
- After Redis loses its data, a job restores it from MySQL.
- Drift, stuck orders and dead-letter messages are visible on a dashboard.
- Three failures are caused on the real stack. Each ends with no seat sold twice and no drift, and the recovery time is recorded.
- A final benchmark compares the baseline with the finished design.

**Non-goals:** alert messages, tracing, replaying dead-letter messages, notification-service, slow-network tests, metrics for baseline, payment and waiting-room, Redis on disk, more than one Redis.

**Failure even if it works:** a doc says "always recovers" or gives a recovery time that wasn't measured.

## Terms
- **Drift:** Redis and MySQL disagree about a seat.
- **Reconciler:** a job that finds drift and repairs it.
- **Metric:** a number a service publishes, such as "unsent messages: 3". A **counter** only goes up; a **gauge** goes up and down.
- **Chaos test:** breaking something on purpose to check that the system recovers.

## Approaches
- **Redis data loss** (decision 032): **repair from MySQL (chosen)** / also pause holds / Redis log on disk.
- **Dashboards** (decision 033): **Prometheus and Grafana (chosen)** / OpenTelemetry / metrics page only.
- **Chaos** (decision 034): **bash script (chosen)** / Toxiproxy / Pumba.

## Part 1: reconciler (inventory-service)
`HoldSweeper` becomes `Reconciler` and still runs every 30s. MySQL is the record; Redis is corrected to match.

| Drift | Action |
|---|---|
| Held in Redis for over 60s, no MySQL row (exists today) | Free it |
| Sold in MySQL, but free, held or owned by another order in Redis | Mark it sold in Redis for the order MySQL names |
| Live hold in MySQL, nothing in Redis | Restore the hold, ending at its original time |
| Seat in MySQL, missing from the event's seat list in Redis | Add it back |
| Live hold in MySQL, but another order holds the seat in Redis | Only count it. The Redis holder can buy; the other order is rejected, or its hold runs out |
| Sold in Redis, not in MySQL | Only count it. A sale may be halfway, and Kafka retries it |

**Order matters: sold seats, then live holds, then the seat list.** After a full wipe, a claim fails with "not found" until the seat is back in the list. Restoring the list last means no sold or held seat is claimable during the repair. This is better than decision 032 assumed: two people can hold one seat after an old snapshot, but normally not after a full wipe.

- Each seat is restored by one Lua script, together with the buyer's 4-seat count. It sets a hold only if the seat is free, so it can't overwrite a new buyer.
- The seat list is compared by size first, and rewritten only if the sizes differ.
- **Cost:** every run checks every sold seat of every event, because events have no end date. The plan measures one run with 10,000 sold seats.
- **Small race:** if a buyer's hold is released while the job is restoring it, the seat can stay blocked until the hold's original end, at most 5 minutes. It can't be sold twice.

## Part 2: metrics and dashboard
Inventory and booking publish `/actuator/prometheus`. Both libraries go in `common`, which only those two services use. Only `health` and `prometheus` are exposed.

| Panel | Metric | From |
|---|---|---|
| Drift found in the last run, by kind | gauge | reconciler |
| Drift repaired, by kind | counter | reconciler |
| Reconciler runs finished | counter | reconciler |
| Unsent outbox rows | gauge | `common`, both services |
| Messages sent to a dead-letter topic | counter, back to 0 on restart | `KafkaErrorConfig` |
| Unfinished and CAPTURE_FAILED orders, by state | gauge | booking-service |
| Hold requests per second, by status, and p99 time | built into Spring Boot | inventory-service |

- The Prometheus and Grafana containers start only with `docker compose --profile monitoring up -d` (my call). The laptop ran low on memory in earlier load tests, and CI doesn't need them.
- Prometheus reads the metrics every 5s. The Grafana dashboard is a file in the repo, so a new clone shows it at once. Viewing needs no login, editing is off, and both ports are bound to 127.0.0.1.

## Part 3: chaos script
`scripts/chaos.sh` runs on the Compose stack, with a new event per scenario. Helpers it shares with `saga-smoke.sh` move to one file.

| Scenario | Steps | Must be true at the end |
|---|---|---|
| booking-service killed mid-order | Place 50 orders, kill it, check in MySQL that some orders are missing or unfinished, start it | All 50 CONFIRMED, 50 sold |
| 30% of payments declined | Place 50 orders with decline rate 0.3 | Every order CONFIRMED or DECLINED, sold = CONFIRMED, a declined seat can be held again |
| Redis killed and wiped | Sell 10 seats, stop booking-service so 10 more stay held, recreate Redis empty, start booking-service after the repair | A sold and a held seat refuse another buyer, a free seat can be held, the 10 held orders become CONFIRMED |

- Every scenario also needs `doubleHeld` = 0 and a later, complete reconciler run that finds no drift.
- If all orders finished before the kill, the scenario fails, because it proved nothing.
- Recovery time runs from starting the service again to the last order finishing. For Redis, it runs until a free seat can be held.
- It runs locally, not in CI (my call): it takes minutes, and the integration tests already cover the repair rules.

## Part 4: final benchmark and docs
- Run `flash-sale.js` against baseline and inventory under the M5 measuring rules, without the monitoring containers.
- Update README, architecture, known limitations, interview questions and resume bullets. Only measured numbers.

## What can go wrong
| Case | Result |
|---|---|
| An order is confirmed after the wipe but before the repair | It is rejected and the payment is cancelled; the seat can stay blocked until the hold's original end |
| Old snapshot, and a second buyer holds a sold seat | The repair corrects Redis; MySQL refuses the second sale |
| That second buyer's order was already confirmed in Redis | The seat still counts towards their 4-seat limit (known gap from M4, stays) |
| Redis or MySQL is down during a run | The run fails and is logged; the next one tries again |
| Two inventory-service copies run the job | Safe, because every repair can be repeated; the work is done twice |
| Waiting room after a Redis wipe | Places are lost and buyers join again (known from M5) |

## Tests
- **Reconciler (real Redis and MySQL):** each row of the drift table; full wipe; original end time and 4-seat count restored; a new buyer's hold is not overwritten; a second run finds nothing; the four existing sweeper tests still pass.
- **Order of repair:** a seat is not claimable before its sale or hold is restored.
- **Metrics:** the page shows each metric; other Actuator pages return 404; a dead-lettered message raises the counter.
- **Whole stack:** `chaos.sh` and `saga-smoke.sh`.

## Build order
Reconciler, then metrics, then dashboard, then chaos script, then benchmark and docs. One task at a time: explain it first, then pause for questions.

## Left to the builder
Class and metric names, dashboard layout, exact script wording.
