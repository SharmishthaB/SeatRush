# Known limitations

Honest list of shortcuts, gaps, and what I would do next.

## Baseline service (Approach A)
- **Stored idempotency results never expire.** The `purchase` table grows forever. Next: a retention window (e.g. delete rows older than 24h), as payment APIs do.
- **The seed endpoint is unauthenticated.** It is only disabled by the `prod` profile. It exists for tests and load tests.
- **Throughput and latency: not measured** (Task 4).
