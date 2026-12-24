# 010: A slow Kafka blocked new seat holds
- Date: 2026-12-24
- Symptom: with the Kafka container paused, 5 new holds each took about 14.6s (normally well under 0.1s). The log showed `Outbox row 1134 not sent, will retry next poll: java.util.concurrent.TimeoutException`, one row every 2 seconds. 16 events ended up as 24 Kafka messages.
- Root cause: two mistakes in `OutboxRelay.relayBatch`.
  1. MySQL's default isolation level, REPEATABLE READ, makes `SELECT ... FOR UPDATE` also lock the gap where new `sent_at = NULL` rows go. Every new hold inserts an outbox row there, so it waited for the relay's transaction. `performance_schema.data_locks` showed the inserts as `X,GAP,INSERT_INTENTION WAITING`.
  2. The 2-second wait was per row, not per batch as the comment said, so 8 rows held those locks for 16 seconds.
- Fix: `relayBatch` uses `Isolation.READ_COMMITTED` (no gap locks, as in the baseline) and one 2-second deadline shared by the batch. After the fix, 5 holds in the same experiment took under 0.1s.
- How we found it: paused Kafka on the running stack, timed new holds, and read MySQL's lock tables while they waited. The old tests only covered sends that fail at once, not sends that never answer.
- Prevention: `OutboxRelayIT.slowKafkaDoesNotBlockNewHolds` and `unconfirmedBatchWaitsOnce`, both seen failing before the fix.
- Interview angle: "My outbox was meant to keep Kafka problems away from buyers, but the relay's read took gap locks that blocked inserts. READ COMMITTED removed the gap locks, and one shared deadline keeps the transaction short."
