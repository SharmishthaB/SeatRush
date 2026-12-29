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
