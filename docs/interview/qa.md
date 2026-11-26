# Interview Q&A (append only)

## Project choice and architecture (decisions 001-003)
- **Q: Ticketing is a classic interview question. Why should I find your version interesting?** A: Because it's measured, not just designed. I built a naive row-lock baseline and the final design, and compared them under load with an oversell count that must be zero. (Numbers: not measured yet.)
- **Q: If Redis says a seat is claimed, why do you still need a MySQL check?** A: Redis and MySQL are separate systems and can drift: a crash between the two writes, or Redis losing data on restart. A conditional `UPDATE ... WHERE status='HELD'` makes MySQL the source of truth, and a reconciler fixes drift.
- **Q: What breaks first at 10x traffic?** A: Planned answer: the waiting room's admission rate and the Kafka consumers. The waiting room throttles entry, and consumers scale by adding Kafka partitions. To be verified by load test.

## Stack (decisions 004-006)
- **Q: Why a sealed interface for events instead of a plain interface or an enum?** A: Each event carries different data (PaymentFailed has a reason), so an enum doesn't fit. Sealed means the compiler knows every type, so a switch that forgets a new event fails to compile instead of failing in production.
- **Q: What does the Maven Wrapper protect you from?** A: "Works on my machine" builds. It pins the Maven version in the repo, so CI and every developer use the same one.
- **Q: How do you keep database passwords out of Git?** A: Docker Compose reads them from a gitignored `.env` file; only `.env.example` with placeholders is committed. Compose refuses to start if a value is missing (`${VAR:?message}`).
