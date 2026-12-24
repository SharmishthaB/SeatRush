# 009: A lost commit reply let two buyers hold one seat
- Date: 2026-12-24
- Symptom: found in an audit, not in real use. With a simulated lost commit reply, buyer 1 got 503, buyer 2 got 200 for the same seat, and buyer 1's retry also returned `HELD`. Stats: `{"holdRows":2,"doubleHeld":1,"held":1}`.
- Root cause: `HoldService.hold` freed the Redis hold on every `RuntimeException`. An exception doesn't prove the save failed: MySQL can commit and the connection can drop before the reply arrives.
- Fix: `HoldService.hold` now frees the seat only on `CannotCreateTransactionException` (nothing was written) or a duplicate-key rejection. Other errors leave it to the 5-minute TTL (decision 018).
- How we found it: reading each failure path and asking "could MySQL have committed already?", then proving it with a test. The first version of that test threw inside the transaction, so it rolled back and showed nothing; throwing from `afterCommit` reproduced the bug.
- Prevention: `HoldApiIT.lostCommitReplyNeverDoubleHolds`, seen failing before the fix. `mysqlFailureReleasesRedisHold` still covers the safe case.
- Interview angle: "My undo step assumed an error means nothing was saved. With a lost commit reply that's false, and the undo itself created the double hold. Now I only undo when I'm certain."
