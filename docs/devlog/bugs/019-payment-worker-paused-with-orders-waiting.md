# 019: The payment worker paused while orders were waiting
- Date: 2026-12-30
- Symptom: found in the M4 audit. The worker handled 50 orders, then always waited 500ms. In the test with 60 orders: `Expected size: 60 but was: 50`. Calculated, not measured: at most about 80 calls per second with the 100ms mock, or 33 if payments took 1s. At that rate 10,000 authorizations take about 5 minutes, as long as a hold lasts.
- Root cause: the same mistake as bug 015, repeated in new code: one batch per poll, even when the batch was full.
- Fix: the scheduled method is now `PaymentWorker.runAll()`, which repeats `runOnce()` while batches are full. It needed bug 018 fixed first, because a long loop on a shared thread would have blocked the relay.
- How we found it: audit, by comparing the worker with `OutboxRelay.relayAll`.
- Prevention: `PaymentWorkerIT.runAllRepeatsWhileBatchesAreFull`.
- Interview angle: "I had fixed this in the outbox relay and then repeated it in the payment worker. When you fix a bug, look for the same pattern elsewhere, and remember it when you write the next poller."
