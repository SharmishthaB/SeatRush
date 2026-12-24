# 015: A big outbox backlog drained at about 100 events per second
- Date: 2026-12-24
- Symptom: in the first M3 load run, 500 holds took up to 5.9s to reach Kafka. By the same math, 10,000 would take at least 100 seconds of a 5-minute hold.
- Root cause: `OutboxRelay` sent one batch of 100, then waited 1 second even when more rows were ready.
- Fix: the scheduled method is now `relayAll()`, which repeats `relayBatch()` while batches are full. A failed send makes the batch count smaller, so the loop stops and the next poll retries. Each batch has its own transaction through `TransactionTemplate` (as in the baseline), because a call to an `@Transactional` method in the same class skips Spring's proxy.
- How we found it: audit, from the lag we had already measured.
- Prevention: `OutboxRelayIT.relayAllSendsEveryFullBatch` (12 rows, batch size 5); it fails if the loop is removed.
- Interview angle: "A poller should sleep only when it has caught up. A full batch means there's probably more, so go again."
