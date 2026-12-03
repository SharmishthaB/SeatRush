# 004: Reused idempotency keys returned another request's result

- Date: 2026-12-03
- Symptom: `PurchaseApiIT.secondBuyerOfSameSeatGetsSeatTaken` failed in the full run (`expected: 409 but was: 200`) but passed when run alone, where the second buyer correctly got `{"error":"SEAT_TAKEN"}`. Stats showed `oversold: 0`, so no seat was sold twice.
- Root cause: Idempotency keys are global (the `purchase` table's primary key is just `idempotency_key`). Several tests used the literal key `key-1`. `retrySameKeyReturnsSameResult` stored `key-1` → SOLD; the next test's "first buyer" sent `key-1` for a different event and seat, and `PurchaseService.purchaseInTransaction` returned the stored SOLD result without buying anything. The "second buyer" was really the first, so it got 200 too.
- Fix: Tests now build keys from the test's unique `eventId` (`PurchaseApiIT.key(...)`, and `eventId + "-key-" + i` in `PurchaseConcurrencyIT`). The test also now asserts the first buyer got 200.
- How we found it: Asserted the first response's status (also 200), then printed the second body and stats, which showed the test passing in isolation. Pass-alone/fail-together pointed at shared state, and the shared state was the key.
- Prevention: Unique keys per test, plus the first-buyer assertion. The API gap it exposed is fixed by decision 010 (422 on key reuse), with regression test `PurchaseApiIT.reusedKeyWithDifferentRequestReturns422`.
- Interview angle: "A test passed alone but failed in the suite, which means shared state. Here the shared state was my idempotency table. It also exposed a real API gap: a key reused with a different request should be rejected, as payment APIs like Stripe do, not silently answered with someone else's result."
