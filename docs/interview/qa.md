# Interview Q&A (append only)

## Project choice and architecture (decisions 001-003)
- **Q: Ticketing is a classic interview question. Why should I find your version interesting?** A: Because it's measured, not just designed. I built a naive row-lock baseline and the final design, and compared them under load with an oversell count that must be zero. (Numbers: not measured yet.)
- **Q: If Redis says a seat is claimed, why do you still need a MySQL check?** A: Redis and MySQL are separate systems and can drift: a crash between the two writes, or Redis losing data on restart. A conditional `UPDATE ... WHERE status='HELD'` makes MySQL the source of truth, and a reconciler fixes drift.
- **Q: What breaks first at 10x traffic?** A: Planned answer: the waiting room's admission rate and the Kafka consumers. The waiting room throttles entry, and consumers scale by adding Kafka partitions. To be verified by load test.

## Stack (decisions 004-006)
- **Q: Why a sealed interface for events instead of a plain interface or an enum?** A: Each event carries different data (PaymentFailed has a reason), so an enum doesn't fit. Sealed means the compiler knows every type, so a switch that forgets a new event fails to compile instead of failing in production.
- **Q: What does the Maven Wrapper protect you from?** A: "Works on my machine" builds. It pins the Maven version in the repo, so CI and every developer use the same one.
- **Q: How do you keep database passwords out of Git?** A: Docker Compose reads them from a gitignored `.env` file; only `.env.example` with placeholders is committed. Compose refuses to start if a value is missing (`${VAR:?message}`).

## CI (Task 2)
- **Q: Your CI only runs unit tests on one module. How do you know it will catch real problems?** A: For now it proves the code compiles and the `common` tests pass on a clean Linux machine. From Task 3, `verify` also runs the integration tests against a real database, so CI covers the oversell tests too.
- **Q: Why `verify` and not just `test`?** A: `verify` runs every phase up to and including integration-test checks and packaging, so a broken jar or a failing integration test fails CI. `test` stops before those.
- **Q: What would you add to CI as the project grows?** A: A Docker image build per service, then caching and parallel module builds once build time becomes a problem (not measured yet).

## Baseline purchase service (Task 3)
- **Q: Every buyer of a hot seat waits on one row lock while holding a DB connection. What breaks at 10x?** A: The connection pool (20). Waiting transactions hold connections, so new requests can't get one; after Hikari's 2s `connection-timeout` they get 503 instead of hanging. That is the bottleneck the Redis design (Approach B) removes. Throughput: not measured yet (Task 4).
- **Q: Why not just a unique constraint or a conditional UPDATE instead of FOR UPDATE?** A: For the seat alone, `UPDATE seat SET status='SOLD' WHERE id=? AND status='AVAILABLE'` would work and is optimistic. But the per-user limit spans several rows, so I need a lock that serializes one user's purchases. The baseline is deliberately the classic pessimistic version to measure against.
- **Q: How do you know your concurrency test actually exercises contention?** A: 1000 buyers, 100 seats, released at once by a latch, about 10 buyers per seat, up to 200 requests in flight. It asserts zero oversold seats, sold ≤ 100, and successful responses = seats sold. It passed 3 runs in a row; that shows stability, not proof, so the oversell detector also runs in the load test.
- **Q: Your load test targeted 5,000 req/s but you report 1,357. Why the gap, and is the number honest?** A: With ~2s responses, 5,000 VUs can start at most ~2,500 requests/s, so k6 dropped about 65k iterations. 1,357 req/s is what actually completed. I report the achieved rate and keep the dropped count in `docs/metrics.md` next to it.
- **Q: How do you know the connection pool is the bottleneck?** A: I don't yet; it's "Suspected". Median latency sits at the 2s Hikari `connection-timeout` and 53% of responses are 503, which fits queueing for 20 connections. To prove it I'd export Hikari pending-threads metrics, or raise the pool and see whether 503s drop.
- **Q: Two runs gave 71% and 53% 503s. Is your benchmark reliable?** A: Only as a rough baseline. k6, the app and MySQL share one 4-CPU Docker VM, so they compete for CPU. For a real comparison I'd run several times on fixed hardware with the load generator on a separate machine, and report the spread.
