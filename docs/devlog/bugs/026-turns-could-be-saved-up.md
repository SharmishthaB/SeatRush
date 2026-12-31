# 026: Turns could be saved up
- Date: 2026-12-31
- Symptom: found in the M5 audit. With `queue.lua` on a throwaway Redis, 3,000 buyers who came back 50 minutes after joining were all let in within 0.24s, at a rate of 100 per second.
- Root cause: a waiting ticket lived for 1 hour after the last poll, and the 5 minutes only started when the buyer was first seen as admitted. Anyone who stopped polling could use their turn much later, together with everyone else who did the same.
- Fix: `queue.lua` ends a ticket 5 minutes after its turn is due, whether or not the buyer was there. `WaitingRoom` has one ticket lifetime instead of two.
- How we found it: `/ponytail-audit`. The load test missed it, because all its buyers keep polling.
- Prevention: `WaitingRoomIT.ticketEndsFiveMinutesAfterItsTurn`, seen failing before the fix (3,600s left instead of about 400s).
- Interview angle: "My rate limit only held for buyers who behaved. I now start the clock when the turn is due, not when the buyer shows up. Up to 5 minutes of turns can still be saved up; that is the price of letting people be a little late."
