# Known limitations

Honest list of shortcuts, gaps, and what I would do next.

## Baseline service (Approach A)
- **Stored idempotency results never expire.** The `purchase` table grows forever. Next: a retention window (e.g. delete rows older than 24h), as payment APIs do.
- **The seed endpoint is unauthenticated.** It is only disabled by the `prod` profile. It exists for tests and load tests.
- **Sheds over half the traffic under flash-sale load.** Measured 2026-12-07 (docs/metrics.md): ~1,357 req/s, 53.3% 503s, p99 2.64s, oversold 0. Suspected cause: 20-connection pool. Next: M3 Redis claim.
- **Load test is single-machine.** k6 and the service share one 4-CPU Docker VM, and k6 could not reach its 5,000 req/s target (VU cap).
