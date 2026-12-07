# 005: Load test would pass even if purchases were broken
- Date: 2026-12-07
- Symptom: Found in code review of commit `ce66f2f`, not seen in a run. The teardown checks in `loadtest/flash-sale.js` were `oversold === 0` and `sold <= SEATS`. If every purchase failed (e.g. all HTTP 500), `sold` would be 0, both checks would pass and k6 would exit 0.
- Root cause: the checks only guarded against selling too much, never against selling too little. Statuses other than 200/409/503 had no threshold.
- Fix: `teardown()` in `loadtest/flash-sale.js`: replaced `sold <= SEATS` with `'all seats sold exactly once': s.sold === SEATS`.
- How we found it: ponytail review of the Task 4 commit; traced what the gate checks when no seat sells.
- Prevention: verified both directions. Normal run (5,000/s target): checks pass, exit 0, sold 500. Negative run with `-e PEAK_RATE=5` (too little demand to sell out): sold 129, check `all seats sold exactly once` failed, k6 exit 99.
- Interview angle: "My load test only asserted 'no oversell', so a service that sold nothing would have passed. A safety check needs a liveness check beside it. I changed it to 'exactly N sold' and proved it fails by running a load too small to sell out."
