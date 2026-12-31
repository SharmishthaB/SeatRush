# Load tests (k6, run from Docker)

`flash-sale.js`: seeds 500 seats on a fresh event, ramps to 5,000 attempts/s over 60s (unique user and idempotency key each), then checks `/stats`. k6 exits non-zero if a check fails.

| `SERVICE` | Tests | Must be true at the end |
|---|---|---|
| `baseline` (default) | purchase, MySQL locks | `sold == 500`, `oversold == 0` |
| `inventory` | hold, Redis claim | `held == 500`, `holdRows == 500`, `doubleHeld == 0` |

`crowd.js`: 5,000 buyers arrive within 10s and try up to 10 seats each, without queueing. Settings: `BUYERS`, `ARRIVAL_SECONDS`, `TRIES`, `VUS`. Add `-f loadtest/limits.yml` to Compose to give inventory-service only 1 CPU.

`queue.js`: is the waiting room fair? 5,000 buyers join within 10s and wait for their turn, while others try to hold seats without a valid token. Settings: `BUYERS`, `ARRIVAL_SECONDS`, `RATE` (must match `ADMIT_PER_SECOND`), `REFRESHERS`, `JUMPERS_PER_SECOND`.

- Raise the limit per IP address first, because all k6 traffic comes from one: `RATE_LIMIT_PER_IP=1000000 docker compose up -d`.
- Main result: `extra_wait_ms` = real wait - place / rate. Below zero means let in early.
- `waiting_after_turn_ms` above zero means that the queue itself was late.
- The most buyers let in within any 10s, from a saved log:
  ```
  grep -oE "admitted [0-9]+" run.log | awk '{print $2}' | sort -n | awk '{t[NR]=$1; while (t[NR]-t[s+1]>=10000) s++; if (NR-s>m) m=NR-s} END {print m}'
  ```

## Run
1. Start the stack: `.\mvnw.cmd package -DskipTests` then `docker compose up -d --build`.
2. Run (Git Bash):
   ```
   MSYS_NO_PATHCONV=1 docker run --rm --network seatrush_default --env-file .env -e SERVICE=inventory -v "$(pwd -W)/loadtest:/scripts" grafana/k6 run /scripts/flash-sale.js
   ```
   `--env-file .env` gives k6 the `ADMISSION_SECRET`, so it can sign its own tokens.
   The network name is `<folder>_default`; check with `docker network ls`.

Optional env: `-e PEAK_RATE=1000` (a very low rate fails the check, because not every seat gets a buyer), `-e BASE_URL=http://host.docker.internal:8081`.

Results go in `docs/metrics.md`.
