# 028: A timeout test failed once on a busy laptop
- Date: 2027-01-02
- Symptom: `PaymentClientTest.slowReplyTimesOut` failed in one full run: `Expecting actual: 4.7760287S to be less than: 4.5S`. The next full run passed.
- Root cause: the test left only 1.5s between the client's 3s timeout and its own limit. What used up that time is not proven. Suspected: a short stall on the busy laptop. Repeated alone, the call took about 3.1s.
- Fix: in `PaymentClientTest`, the limit is now `OrderStore.LEASE` (10s), the real requirement: a call must end before another worker may take the order. The fake server waits 5s longer than that, so only a timeout can end the call in time.
- How we found it: the full test run before the last M6 commit. Our first idea, that the first call in a new JVM is slow, was wrong: a warm-up call changed nothing (3.05s against 3.08s), so we dropped it.
- Prevention: `PaymentClientTest.slowReplyTimesOutWithinTheLease`. With an 11s timeout in `PaymentClient` it fails, as it should.
- Interview angle: "A timing test should check the requirement, not a number close to the expected result. Mine now compares against the lease, which leaves room for a slow machine and still catches a timeout that is really too long."
