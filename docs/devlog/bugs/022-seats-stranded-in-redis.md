# 022: Seats stranded in Redis
- Date: 2026-12-31
- Symptom: under overload, up to 190 of 500 seats were held in Redis with no hold row in MySQL. Nobody could buy them for 5 minutes.
- Root cause: suspected, not proven: the service gives up on Redis after 2s, but Redis still carries out the claim. The buyer gets a 503 and nothing is saved.
- Fix: new `HoldSweeper` job in inventory-service. Every 30s it frees unsold holds older than 60s that have no MySQL row (`free-stranded.lua`). See decision 029.
- How we found it: the `stranded` count in `loadtest/crowd.js`.
- Prevention: `HoldSweeperIT` (4 tests: old unsaved hold freed; saved, young and sold ones kept). The sweeper has not yet freed a seat in a load test, because no seat was stranded after the other fixes.
- Interview angle: "A timeout doesn't mean the work didn't happen. Redis may have made the claim after I stopped waiting, so a job compares the two stores and frees holds MySQL never recorded."
