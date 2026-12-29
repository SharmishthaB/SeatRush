# 016: A declined order made a correct seat look double-held
- Date: 2026-12-30
- Symptom: found in the M4 audit. After a declined payment, the next buyer of that seat made `doubleHeld` 1 in the inventory stats, although it must always be 0. Repeating the declined buyer's hold request still answered `HELD`.
- Root cause: `ReleaseSeat` freed the seat only in Redis. The hold row in MySQL kept its 5-minute `expires_at`, so two rows for one seat looked active. No seat was really held twice.
- Fix: `SeatCommandListener` first sets the hold's `expires_at` to now (`HoldRepository.expire`), then frees the seat in Redis. The other order would leave a short moment with two active rows. Both steps can be repeated safely.
- How we found it: audit, then ran the stats query in a throwaway MySQL on the two rows this creates.
- Prevention: `SeatSaleIT.releasedHoldIsNoLongerActive`, seen failing before the fix.
- Interview angle: "My correctness check raised a false alarm because an undo step updated Redis but not MySQL. An undo has to cover every store the original step wrote to."
