# Known limitations

Honest list of shortcuts, gaps, and what I would do next.

## Baseline service (Approach A)
- **Stored idempotency results never expire.** The `purchase` table grows forever. Next: a retention window (e.g. delete rows older than 24h), as payment APIs do.
- **The seed endpoint is unauthenticated.** It is only disabled by the `prod` profile. It exists for tests and load tests.
- **Sheds over half the traffic under flash-sale load.** Measured 2026-12-07 (docs/metrics.md): ~1,357 req/s, 53.3% 503s, p99 2.64s, oversold 0. Suspected cause: 20-connection pool. The M3 Redis claim returned no 503s under the same load.
- **Load test is single-machine.** k6 and the service share one 4-CPU Docker VM, and k6 could not reach its 5,000 req/s target (VU cap).

## Inventory service (M3)
- **Redis and MySQL can disagree for up to 5 minutes.** If the process dies between the Redis claim and the MySQL write, the seat stays blocked until the TTL frees it. The same happens after a MySQL error whose outcome is unknown (decision 018). A job now frees seats that were never saved after about 60-90s (decision 029); the full reconciler is M6.
- **Losing Redis data loses the live holds.** Compose gives Redis no volume, and nothing rebuilds holds or seat lists from MySQL. A held seat could then be claimed again once seats are re-seeded. A sold seat can't be sold twice, because MySQL refuses the second sale, but the losing order still counts towards that buyer's 4-seat limit.
- **A freed stranded seat still counts for its buyer.** Their 4-seat limit includes it until the hold's 5 minutes are over.
- **Outbox delivery is at-least-once and can reorder after a partial failure.** booking-service and inventory-service ignore repeats. Sent rows are never deleted.
- **Maximum throughput is not measured.** The load test averages about 2,500 req/s, and the service completed about 95-97% of it.
- **Local Kafka and Redis have no encryption or login.** Development only; Compose ports are bound to 127.0.0.1, so other machines can't reach them.

## Booking saga (M4)
- **payment-service forgets everything on restart.** A sold order whose payment is forgotten ends in CAPTURE_FAILED. It is a mock; a real gateway keeps its own records.
- **An order can wait in CONFIRMING without a limit.** Cancelling on a guess would be wrong, because the seat may already be sold. If its `ConfirmSeat` message ends in the dead-letter topic, the order waits until someone replays it.
- **Nobody is alerted.** Dead-letter messages and CAPTURE_FAILED orders are only visible if you look for them, and replaying is manual. Next: metrics and alerts (M6).
- **Repeating a hold request after a sale can say EXPIRED.** The hold endpoint knows only about holds. `GET /api/bookings/{orderRef}` has the real status.
- **`X-User-Id` is trusted.** There is no login, so anyone who knows an order number and its user ID can read that order.
- **No amounts or prices.** The mock authorizes "a payment", not a sum of money.
- **Not load-tested.** The end-to-end check used 100 orders; the k6 test still covers only holds.

## All services
- **Virtual threads can still hang a service.** Java can't free a carrier thread while it loads a class (JDK-8371045). It hung inventory-service on 1 CPU (bug 020). 16 carriers make it much less likely, not impossible. Next: remove the flag once Java fixes it, or restart a service automatically. Compose only marks it `unhealthy`.

## Waiting room (M5)
- **Fairness under load is not measured yet** (M5 Task 5).
- **The older hold load tests don't work right now.** `crowd.js` and `flash-sale.js` send no token, so every hold gets a 403. Fixed in M5 Task 5.
- **A failed attempt counts too.** Ten hold requests in 10 seconds, even for taken seats, and the buyer has to wait.
- **Any event ID gets a queue.** The waiting room has no list of concerts, so made-up events fill Redis until their keys expire (24 hours for a queue, 1 hour for a waiting ticket). The limit per IP address slows this down.
- **One person can queue under many names.** There is no login, so each user ID gets its own place.
