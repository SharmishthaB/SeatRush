# Review to-do (for me, the project owner)

Code I still need to read and be able to explain. Claude adds items after each task; only I tick them off.

## M4 Task 1: mock payment-service
- [ ] `payment-service/.../Payments.java`: why each action runs inside `compute(...)`, so two copies of a call can't both decide.
- [ ] `Payments.cancel` on an unknown payment: why it saves CANCELLED (it blocks an authorize call that arrives late).
- [ ] `PaymentController.reply`: why it changes the state first and waits afterwards (it creates a real "lost reply").
- [ ] `PaymentsTest.everyStateAndAction`: the 15 state and action combinations, as a summary of the rules.

## M4 Task 2: shared messages, outbox and error handling
- [ ] `common/.../events/`: which records are events, which are commands, and who sends each.
- [ ] `common/.../messaging/SeatEventReader.java`: the four reasons a message is unreadable, and why missing fields must fail here.
- [ ] `common/.../messaging/KafkaErrorConfig.java`: what is retried, for how long, and what skips straight to the dead-letter topic.
- [ ] `common/.../outbox/Outbox.java`: why `Propagation.MANDATORY`.
- [ ] `InventoryApplication.java`: why it needs three annotations that name `dev.seatrush.common`.

## M4 Task 3: inventory-service sells seats
- [ ] `inventory-service/.../SeatSaleService.java`: the order of the three steps, and what happens if the service dies between them.
- [ ] `SaleStore.sell` and `SeatRepository.sell`: the final guard, and why it looks up the owner again when no row changed.
- [ ] `redis/confirm.lua` and the end of `redis/claim.lua`: why sold seats get an infinite score, and when the user's list may expire.
- [ ] `SeatCommandListener.java`: how the sealed `switch` handles messages that aren't commands.
- [ ] `SeatSaleIT.java`: pick two tests and explain the real failure each one imitates.

## M4 Task 4: booking-service orders and replies
- [ ] `booking-service/.../OrderStatus.java`: draw the state machine from memory, including who triggers each move.
- [ ] `OrderRepository.move` and `OrderStore.move`: how one `WHERE` clause handles repeated and late messages, and why the command is saved in the same transaction.
- [ ] `SeatEventListener.java`: why it never calls payment-service.
- [ ] `BookingController.java`: why another user's order gives 404 instead of 403.
- [ ] `OrderFlowIT.java`: the three failure tests (unreadable, temporary, lasting).

## M4 Task 5: payment worker
- [ ] `booking-service/.../PaymentWorker.java`: follow one order through `authorize`, `capture` and `cancel`, and name the pivot.
- [ ] `OrderStore.claimDue`: how the lease works, and why it uses READ COMMITTED.
- [ ] `PaymentWorker.runOnce`: why the transaction ends before the HTTP calls start.
- [ ] `PaymentWorker.handle`: why a payment failure and any other error are treated differently.
- [ ] `PaymentClient.java`: how the timeouts relate to the 10s lease.
- [ ] `PaymentWorkerIT.deadlineDuringRetriesNeverAuthorizesAgain`: tell this story in your own words.

## M4 Task 6: the whole saga
- [ ] `scripts/saga-smoke.sh`: what each of the two parts proves, and why it uses a new concert every run.
- [ ] `docker-compose.yml`: why booking-service doesn't wait for payment-service.
- [ ] `docs/architecture.md`: draw the saga diagram from memory.
- [ ] `docs/known-limitations.md`, section "Booking saga (M4)": be ready to explain each gap before an interviewer finds it.

## M4 audit fixes
- [ ] `OrderRepository.findDue` and `OrderStore.claimDue`: why one status per query, and what `FORCE INDEX` protects.
- [ ] `BookingApplication.taskScheduler`: what goes wrong with one thread.
- [ ] `PaymentWorker.runAll`: why the loop stops, even when payment-service is down.
- [ ] `SeatCommandListener`, `ReleaseSeat` case: why MySQL comes before Redis here.
- [ ] `PaymentWorkerIT.secondWorkerTakesTheRemainingOrders`: how it makes two claims overlap.

## 2026-12-31: hang and audit fixes
- [ ] The four `Dockerfile`s: what a carrier thread is, and why 16.
- [ ] `HoldService.hold`: why the Redis check comes first, and why it isn't the real claim.
- [ ] `Reconciler.freeStranded` (was `HoldSweeper`) and `free-stranded.lua`: why 60 seconds, and what still protects the sale if it is wrong.
- [ ] `PaymentWorker.runOnce`: `execute` compared with `submit`.
- [ ] `docker-compose.yml`, health checks: what "unhealthy" does and doesn't do.

## M5 Task 2: token and rate limit
- [ ] `admission/.../AdmissionTokens.isValid`: the order of the checks, and why the signature comes first.
- [ ] `AdmissionTokens.subject`: what could go wrong without encoding the IDs.
- [ ] `redis/rate-limit.lua`: why it is a script, and why only the first request sets the expiry.
- [ ] `AdmissionTokensTest.formatIsStable`: why the expected signature came from `openssl`.

## M5 Task 3: waiting room service
- [ ] `redis/queue.lua`: work through one example by hand: rate 100, 812 waiting, 2 seconds pass.
- [ ] `queue.lua`: why unused turns are dropped but part of a turn is kept.
- [ ] `queue.lua`: why polling extends a waiting ticket but not an admitted one.
- [ ] `QueueController.check`: why `}` is refused (bug 025), and why the limit counts IP addresses.

## M5 Task 4: holds need a token
- [ ] `HoldController.hold`: the order of the checks, and what each status code tells the buyer.
- [ ] `HoldApiIT.badTokenIs403EvenWhenRedisIsFrozen`: how it proves that order.
- [ ] `docker-compose.yml`: why two services get the same `ADMISSION_SECRET`.
- [ ] `scripts/saga-smoke.sh`: `admit` and step 0.

## M5 Task 5: fairness test
- [ ] `loadtest/queue.js`: `extra_wait_ms` compared with `waiting_after_turn_ms`, and why both are needed.
- [ ] `docs/metrics.md`, the last section: which claim failed, and what we do and don't know about the cause.

## M5 final review
- [ ] `queue.lua`, last block: why the ticket's end is counted from the turn, and why it is set again on every poll (bug 026).
- [ ] `docs/metrics.md`, "After the audit fix": why we also measured the old version.

## M6 Task 1: reconciler
- [ ] `Reconciler.reconcile`: the order of the steps, and why the seat list comes last.
- [ ] `redis/restore.lua`: why a sale may replace another order, but a live hold may not.
- [ ] `HoldRepository.findLiveHolds`: why sold seats are left out.
- [ ] `ReconcilerIT.failedRepairKeepsSeatsUnclaimable`: the failure it imitates.

## M6 Task 2: metrics
- [ ] `Reconciler.run`: why the gauges and the timer are set only after a finished run.
- [ ] `KafkaErrorConfig`: why the counter goes up after sending the message, not before.
- [ ] `OrderMetrics`: when the count in MySQL runs, and what it costs.
- [ ] `MetricsIT.failedRunIsNotCounted`: what would go wrong without it.

## M6 Task 3: dashboard
- [ ] `docker/prometheus/prometheus.yml`: why the targets are service names and not `localhost`.
- [ ] `docker/grafana/dashboards/seatrush.json`: the two hold queries (`rate`, `histogram_quantile`), and why dead letters need `or vector(0)`.
- [ ] `docker-compose.yml`: what the profile does, and why turning off Grafana's login form is not enough.
- [ ] `docs/metrics.md`, "M6: cost of a reconciler run": where the time went, and why batches helped.
- [ ] `RedisInventory.readHolds`: why the order of the answers matters, and why a pipeline is not a transaction.

## M6 Task 4: chaos script
- [ ] `scripts/chaos.sh`, `booking`: why it kills instead of stops, and what "killed too late" prevents.
- [ ] `scripts/chaos.sh`, `redis`: why booking-service is stopped first, and why the volume name is compared.
- [ ] `wait_for_no_drift`: why it waits for two more runs and not one.
- [ ] `docs/metrics.md`, last section: why 16-18s is not the worst case.

## M6 Task 5: final benchmark
- [ ] `docs/metrics.md`, last section: what the comparison shows, and which two claims it can't support.

## M6 branch review
- [ ] `Reconciler.reconcile`: why incomplete seat lists are found first but restored last (bug 027).
