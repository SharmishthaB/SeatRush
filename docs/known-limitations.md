# Known limitations

Honest list of shortcuts, gaps, and what I would do next.

## Baseline service (Approach A)
- **Stored idempotency results never expire.** The `purchase` table grows forever. Next: a retention window (e.g. delete rows older than 24h), as payment APIs do.
- **The seed endpoint is unauthenticated.** It is only disabled by the `prod` profile. It exists for tests and load tests.
- **Sheds over half the traffic under flash-sale load.** Measured 2026-12-07 (docs/metrics.md): ~1,357 req/s, 53.3% 503s, p99 2.64s, oversold 0. Suspected cause: 20-connection pool. The Redis claim returned no 503s under the same load. In the final benchmark (2027-01-02) the baseline still refused about 57%.
- **Load test is single-machine.** k6 and the service share one 4-CPU Docker VM, and k6 could not reach its 5,000 req/s target (VU cap).

## Inventory service (M3)
- **Redis and MySQL can disagree for a while.** If the process dies between the Redis claim and the MySQL write, or MySQL's answer is lost (decision 018), the seat stays blocked. The reconciler frees it after about 60-90s (decision 029).
- **After Redis loses its data, holds stop until the repair.** Compose gives Redis no named volume. The reconciler restores seats, sales and live holds from MySQL (decision 032), but runs only every 30s. Until then buyers get "not found", and an order confirmed in that gap is rejected. On the running stack this took 16-18s in four runs; the worst case is about 30s plus the run (`docs/metrics.md`).
- **An old Redis snapshot can let two people hold one seat.** The reconciler only counts this, because Redis already gave the seat to the newer buyer. MySQL still refuses a second sale. If the losing order had already been confirmed in Redis, the seat counts towards that buyer's 4-seat limit for good.
- **A released seat can be blocked again for up to 5 minutes.** This needs the release to happen while the reconciler is restoring that same hold.
- **Every reconciler run reads every sold seat of every event.** Events have no end date, so the work only grows. With 34,903 sold seats a run took about 0.9s, and 3.2s when it had to restore 10,000 of them (`docs/metrics.md`). Larger amounts are not measured.
- **A freed stranded seat still counts for its buyer.** Their 4-seat limit includes it until the hold's 5 minutes are over.
- **Outbox delivery is at-least-once and can reorder after a partial failure.** booking-service and inventory-service ignore repeats. Sent rows are never deleted.
- **Maximum throughput is not measured.** The load test averages about 2,500 req/s, and the service completed about 99.8% of it.
- **Local Kafka and Redis have no encryption or login.** Development only; Compose ports are bound to 127.0.0.1, so other machines can't reach them.

## Booking saga (M4)
- **payment-service forgets everything on restart.** A sold order whose payment is forgotten ends in CAPTURE_FAILED. It is a mock; a real gateway keeps its own records.
- **An order can wait in CONFIRMING without a limit.** Cancelling on a guess would be wrong, because the seat may already be sold. If its `ConfirmSeat` message ends in the dead-letter topic, the order waits until someone replays it.
- **Nobody is alerted.** Dead-letter messages and CAPTURE_FAILED orders are counted on the metrics page, but someone has to look. Replaying is manual.
- **Repeating a hold request after a sale can say EXPIRED.** The hold endpoint knows only about holds. `GET /api/bookings/{orderRef}` has the real status.
- **`X-User-Id` is trusted.** There is no login, so anyone who knows an order number and its user ID can read that order.
- **After a crash, orders wait about 45s.** Kafka gives a killed consumer's messages to the new one only after its session timeout. A shorter timeout would speed this up, but a service that is only slow could then lose its messages to another copy.
- **No amounts or prices.** The mock authorizes "a payment", not a sum of money.
- **Its speed is not measured.** The k6 test times only holds. The 500 orders behind each run all finished, but we didn't time them.

## Metrics (M6)
- **The metrics page has no login.** Anyone who can reach the service port can read it. Compose binds the ports to 127.0.0.1. A real deployment should put it on a separate, private port.
- **While MySQL is down, the order and outbox numbers are missing,** because they are counted in MySQL.
- **Counters start at 0 again after a restart.** That includes dead-letter messages; the messages themselves stay in Kafka.
- **baseline, payment and waiting-room publish nothing.**
- **The chaos script covers three failures only.** Slow or broken networks, MySQL or Kafka going down, and two failures at once are not tested.

## All services
- **Virtual threads can still hang a service.** Java can't free a carrier thread while it loads a class (JDK-8371045). It hung inventory-service on 1 CPU (bug 020). 16 carriers make it much less likely, not impossible. Next: remove the flag once Java fixes it, or restart a service automatically. Compose only marks it `unhealthy`.

## Waiting room (M5)
- **Slow just after startup.** With 5,000 buyers joining right after a cold start, replies took up to 13s and buyers got in a median of 7.5s late. Send it some traffic before a sale. Once warm, the worst buyers were still 3.4-8.2s late, on one laptop that also ran the load test (`docs/metrics.md`).
- **A failed attempt counts too.** Ten hold requests in 10 seconds, even for taken seats, and the buyer has to wait.
- **Any event ID gets a queue.** The waiting room has no list of concerts, so made-up events fill Redis until their keys expire (24 hours for a queue, 5 minutes after its turn for a ticket). The limit per IP address slows this down.
- **One person can queue under many names.** There is no login, so each user ID gets its own place.
- **After an outage, everyone whose turn passed gets in at once.** In a test with an 11s gap, 2,405 buyers entered within 10s instead of about 1,000. A cap on turns per step would prevent it, but would make everyone else wait longer.
- **Asking more often helps a little.** A buyer who asks every 0.2s notices their turn about a second sooner (median) than one who asks every 2s. Their place doesn't change.
- **Entry is not perfectly even.** Turns pass at exactly 100 per second, but buyers notice them late and unevenly. In ten measured runs the busiest 10s had 1,115 to 1,417 entries instead of 1,000.
- **Up to 5 minutes of turns can be saved up.** Buyers who stay away on purpose can come in together within 5 minutes of their turns (bug 026).
- **Doesn't work behind a load balancer yet.** Every buyer would appear to have the load balancer's address and share one limit, so most would get a 429. Before a real deployment: trust the forwarded address, but only from our own load balancer.
- **Tokens can't be cancelled.** They run out after 5 minutes.
- **Shared addresses share a limit.** Many buyers behind one IP address (an office, a mobile network) share 500 requests per 10s. A bot with many addresses avoids it.
- **Nobody in the queue is told that the seats are gone.**
- **The queue and the holds share one Redis**, so flooding the queue could slow down holds.
