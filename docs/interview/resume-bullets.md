# Resume bullets (drafts)

- Built a flash-sale seat purchase service in Java 25 / Spring Boot 4 that serializes concurrent buyers with MySQL `SELECT ... FOR UPDATE` row locks, idempotency keys and a per-user quota lock, verified oversell-free by Testcontainers integration tests racing 1000 buyers for 100 seats. **Draft: needs measurement** (throughput/latency not measured; test result is a correctness check, not a benchmark).
