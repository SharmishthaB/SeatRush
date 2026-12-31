# 021: Losing buyers waited for MySQL
- Date: 2026-12-31
- Symptom: under overload on 1 CPU, most 503s were `HikariPool-1 - Connection is not available, request timed out` (10,694 of 12,944 in one run).
- Root cause: `HoldService.hold` looked up the idempotency key in MySQL before asking Redis whether the seat was free. In a rush most requests are for taken seats, and each of them waited for one of 20 connections.
- Fix: `HoldService.hold` first calls the new `RedisInventory.isHeldByAnother` and answers `TAKEN` without MySQL. Behaviour change: retrying an expired hold whose seat now belongs to someone else returns 409 `TAKEN` instead of 200 `EXPIRED`.
- How we found it: `/ponytail-audit`, backed by the 503 reasons in the load test's log.
- Prevention: `HoldApiIT.takenSeatIsRefusedWithoutAskingMySql` and `retryAfterSomeoneElseTookTheSeatIsTaken`.
- Interview angle: "Redis was supposed to turn losers away cheaply, but every request still hit MySQL first for its retry key. I check Redis first now, so losing buyers never wait for a database connection."
