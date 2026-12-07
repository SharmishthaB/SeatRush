# Resume bullets (drafts)

- Built a flash-sale seat purchase service in Java 25 / Spring Boot 4 that serializes concurrent buyers with MySQL `SELECT ... FOR UPDATE` row locks, idempotency keys and a per-user quota lock, verified oversell-free by Testcontainers integration tests racing 1000 buyers for 100 seats. Load-tested with k6 (open arrival-rate model): 0 oversells at ~1,357 req/s, p99 2.64s on a single laptop (docs/metrics.md). **Verified** (numbers are a single-machine baseline).
