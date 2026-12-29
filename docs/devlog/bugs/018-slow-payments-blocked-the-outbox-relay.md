# 018: Slow payments blocked the outbox relay
- Date: 2026-12-30
- Symptom: found in the M4 audit. While one scheduled job was busy, another did not run. In a small program with the same Spring scheduler, a job due every 1s ran only every 3.5s next to a job that takes 3s.
- Root cause: with virtual threads on, Spring Boot uses `SimpleAsyncTaskScheduler`, which runs all `fixedDelay` jobs on one thread. In booking-service, `PaymentWorker` and `OutboxRelay` shared it, so slow payment calls also delayed `ConfirmSeat` messages for orders that were already authorized. A slow Kafka would delay payments the same way.
- Fix: `BookingApplication.taskScheduler`, a `ThreadPoolTaskScheduler` with two threads. inventory-service has only one scheduled job, so it needs no change.
- How we found it: audit, by reading Spring's scheduler class and timing it.
- Prevention: `PaymentWorkerIT.oneSlowScheduledJobDoesNotBlockAnother`, seen failing before the fix.
- Interview angle: "Virtual threads don't make scheduled jobs parallel: fixed-delay jobs still shared one thread. Two unrelated jobs need a thread each, or one slow dependency slows both."
