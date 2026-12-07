# Load tests (k6, run from Docker)

`flash-sale.js`: seeds 500 seats on a fresh event, ramps to 5,000 purchase attempts/s over 60s (unique user and idempotency key each), then checks `/stats` for `oversold == 0`. k6 exits non-zero if that check fails.

## Run
1. Start the stack: `.\mvnw.cmd package -DskipTests` then `docker compose up -d --build`.
2. Run (Git Bash):
   ```
   MSYS_NO_PATHCONV=1 docker run --rm --network resumeproj_default -v "$(pwd -W)/loadtest:/scripts" grafana/k6 run /scripts/flash-sale.js
   ```
   The network name is `<folder>_default`; check with `docker network ls`.

Optional env: `-e PEAK_RATE=1000`, `-e BASE_URL=http://host.docker.internal:8080`.

Results go in `docs/metrics.md`.
