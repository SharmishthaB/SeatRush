# Known limitations

Honest list of shortcuts, gaps, and what I would do next.

## Baseline service (Approach A)
- **Stored idempotency results never expire.** The `purchase` table grows forever. Next: a retention window (e.g. delete rows older than 24h), as payment APIs do.
- **The seed endpoint is unauthenticated.** It is only disabled by the `prod` profile. It exists for tests and load tests.
- **Sheds over half the traffic under flash-sale load.** Measured 2026-12-07 (docs/metrics.md): ~1,357 req/s, 53.3% 503s, p99 2.64s, oversold 0. Suspected cause: 20-connection pool. The M3 Redis claim returned no 503s under the same load.
- **Load test is single-machine.** k6 and the service share one 4-CPU Docker VM, and k6 could not reach its 5,000 req/s target (VU cap).

## Inventory service (M3)
- **It holds seats but doesn't sell them.** A hold expires after 5 minutes and nothing turns it into a booking yet. Next: the payment and booking saga (M4).
- **Redis and MySQL can disagree for up to 5 minutes.** If the process dies between the Redis claim and the MySQL write, the seat stays blocked until the TTL frees it. The same happens after a MySQL error whose outcome is unknown (decision 018). Next: a reconciler (M6).
- **Losing Redis data loses the live holds.** Compose gives Redis no volume, and nothing rebuilds holds or seat lists from MySQL. A held seat could then be claimed again once seats are re-seeded.
- **Every hold request reads MySQL first** (idempotency lookup), so losers still use a pooled connection. It caused no 503s in the M3 runs; the limit was not measured.
- **Outbox delivery is at-least-once and can reorder after a partial failure.** Consumers must deduplicate (M4). Sent rows are never deleted.
- **Maximum throughput is not measured.** The load test averages about 2,500 req/s, and the service completed about 95-97% of it.
- **Local Kafka and Redis have no encryption or login.** Development only; Compose ports are bound to 127.0.0.1, so other machines can't reach them.
