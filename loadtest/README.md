# Load tests (k6, run from Docker)

`flash-sale.js`: seeds 500 seats on a fresh event, ramps to 5,000 attempts/s over 60s (unique user and idempotency key each), then checks `/stats`. k6 exits non-zero if a check fails.

| `SERVICE` | Tests | Must be true at the end |
|---|---|---|
| `baseline` (default) | purchase, MySQL locks | `sold == 500`, `oversold == 0` |
| `inventory` | hold, Redis claim | `held == 500`, `holdRows == 500`, `doubleHeld == 0` |

## Run
1. Start the stack: `.\mvnw.cmd package -DskipTests` then `docker compose up -d --build`.
2. Run (Git Bash):
   ```
   MSYS_NO_PATHCONV=1 docker run --rm --network seatrush_default -e SERVICE=inventory -v "$(pwd -W)/loadtest:/scripts" grafana/k6 run /scripts/flash-sale.js
   ```
   The network name is `<folder>_default`; check with `docker network ls`.

Optional env: `-e PEAK_RATE=1000` (a very low rate fails the check, because not every seat gets a buyer), `-e BASE_URL=http://host.docker.internal:8081`.

Results go in `docs/metrics.md`.
