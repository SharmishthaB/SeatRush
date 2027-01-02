# 027: Redis emptied during a reconciler run made sold seats claimable
- Date: 2027-01-02
- Symptom: found in the M6 branch review. In a test that empties Redis right after the run has read the holds, another buyer's claim of a sold seat returned `HELD`. MySQL would still refuse a second sale.
- Root cause: the run compared MySQL with what it had read before the wipe, so no sale looked missing. At the end it did look at Redis again, saw that the seat list was gone, and restored it. The list was back without the sales, until the next run.
- Fix: `Reconciler.reconcile` now checks which seat lists are incomplete before it reads the holds (`eventsWithMissingSeats`), and restores only those at the end. After a wipe in the middle, the next run repairs everything in the right order.
- How we found it: by asking, for each step of the run, what happens if Redis is emptied right before it. The chaos script missed it, because it always empties Redis between two runs.
- Prevention: `ReconcilerIT.wipeDuringARunKeepsSoldSeatsUnclaimable`, seen failing before the fix. Not covered: Redis emptied a second time during the run that repairs the first wipe.
- Interview angle: "My repair was safe only if Redis stayed up during it. I mixed old data with a fresh check. Now every decision to restore the seat list is made before the holds are read, so a wipe in between just leaves the work to the next run."
