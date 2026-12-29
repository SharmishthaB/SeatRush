# 017: A second payment worker got no orders
- Date: 2026-12-30
- Symptom: found in the M4 audit. While one worker's claim transaction was open, a second got 0 orders, although more were due. In the test: `Expected size: 20 but was: 0`.
- Root cause: `OrderRepository.findDue` asked for three statuses at once, ordered by time. The index is sorted by time only within one status, so MySQL read and sorted all due orders before applying the limit. InnoDB locks every row it reads, so all due orders were locked and `SKIP LOCKED` skipped them all.
- Fix: `findDue` takes one status and `OrderStore.claimDue` calls it for CAPTURING, AUTHORIZING and CANCELLING until the batch is full. The query uses `FORCE INDEX (idx_order_due)`. Our first try, without it, still failed the test: on a small table MySQL ignored the index and sorted again.
- How we found it: audit, then `EXPLAIN` ("Using filesort") and `performance_schema.data_locks` in a throwaway MySQL. Numbers: `docs/metrics.md`.
- Prevention: `PaymentWorkerIT.secondWorkerTakesTheRemainingOrders` claims twice with overlapping transactions. The old test claimed one after the other, so it could not see this.
- Interview angle: "SKIP LOCKED only helps if each worker locks just the rows it takes. A sort before the LIMIT made one worker lock the whole queue. I read the lock table to prove it and made the query follow the index."
