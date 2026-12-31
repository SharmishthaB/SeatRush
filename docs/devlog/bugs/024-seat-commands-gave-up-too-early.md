# 024: Seat commands gave up too early
- Date: 2026-12-31
- Symptom: none seen in practice. A `ConfirmSeat` message that failed for 60s would go to the dead-letter topic and leave its order in CONFIRMING until a person replays it.
- Root cause: the Kafka listener shares 20 MySQL connections with buyers, and a rush can keep them busy for longer than 60s. The log showed connection timeouts on the listener's thread during a load test.
- Fix: `seatrush.kafka.retry-ms` in inventory-service is now 300000 (5 minutes, as long as a hold lasts). booking-service keeps 60s.
- How we found it: `/ponytail-audit`.
- Prevention: a comment beside the setting. No automated test, because it is one configuration value.
- Interview angle: "The payment is already reserved when this message arrives, so giving up after a minute is worse than waiting. The cost is that one bad message can hold up its concert's queue for 5 minutes."
