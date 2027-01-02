#!/bin/bash
# Breaks the running Compose stack on purpose and checks that it recovers (decision 034). Exits non-zero on the first failure.
# Usage: bash scripts/chaos.sh [booking|declines|redis]   (default: all three; after docker compose up -d --build)
# The redis scenario deletes everything in the local Redis, including waiting-room places.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh

metrics() { curl -sSf --retry 20 --retry-delay 1 --retry-all-errors localhost:8081/actuator/prometheus; }
finished_runs() { metrics | awk '/^seatrush_reconciler_run_seconds_count/ {print int($2)}'; }
drift() { metrics | awk '/^seatrush_drift_found/ && $2 > 0'; }

# Needs two more runs, because the first may have started before the last change.
wait_for_no_drift() {
  local first end=$((SECONDS + 120))
  first=$(finished_runs)
  while [ $SECONDS -lt $end ]; do
    if [ "$(finished_runs)" -ge $((first + 2)) ] && [ -z "$(drift)" ]; then echo "   no drift"; return; fi
    sleep 2
  done
  fail "after 120s: $(($(finished_runs) - first)) more finished reconciler runs (need 2), drift: $(drift)"
}

booking_sql() {
  docker compose exec -T mysql sh -c 'MYSQL_PWD=$MYSQL_PASSWORD mysql -u"$MYSQL_USER" -N seatrush_booking -e "$1"' _ "$1"
}
count_orders() { booking_sql "SELECT COUNT(*) FROM booking_order WHERE event_id = '$EVENT' AND status IN ($1)"; } # quoted statuses
order_summary() { booking_sql "SELECT status, COUNT(*) FROM booking_order WHERE event_id = '$EVENT' GROUP BY status" | tr '\t\n' '= '; }

wait_for_orders() { # quoted statuses, count
  local end=$((SECONDS + 120))
  while [ $SECONDS -lt $end ]; do
    [ "$(count_orders "$1")" = "$2" ] && return
    sleep 0.5
  done
  fail "expected $2 orders in $1 within 120s, found: $(order_summary)"
}

stat() { curl -sSf "$INVENTORY/$EVENT/stats" | grep -o "\"$1\":[0-9]*" | cut -d: -f2; }
expect_stat() { # name, expected number
  local actual
  actual=$(stat "$1")
  [ "$actual" = "$2" ] || fail "$1 is $actual, expected $2"
}

start_event() { # scenario, seats
  EVENT="chaos-$1-$(date +%s)-$RANDOM"
  mapfile -t SEATS < <(curl -sSf -X POST "$INVENTORY/$EVENT/seed?seats=$2" | grep -oE '[0-9a-f-]{36}')
  [ "${#SEATS[@]}" = "$2" ] || fail "seeded ${#SEATS[@]} seats, expected $2"
}

hold_seats() { # from, to: seat numbers, each for its own buyer, all at once
  local i pid pids=()
  for i in $(seq "$1" "$2"); do hold "${SEATS[i]}" "buyer-$i" > /dev/null & pids+=($!); done
  for pid in "${pids[@]}"; do wait "$pid" || fail "a hold failed"; done
}

try_hold() { # seat, user, token -> status code
  curl -s -o /dev/null -w '%{http_code}' -X POST -H "X-User-Id: $2" -H "Idempotency-Key: $EVENT-$2" \
    -H "X-Admission-Token: $3" "$INVENTORY/$EVENT/seats/$1/hold" || true # 000 if there was no answer
}

expect_taken() { # seat, user
  local token code
  token=$(admit "$2")
  code=$(try_hold "$1" "$2" "$token")
  [ "$code" = 409 ] || fail "another buyer got $code for a taken seat, expected 409"
}

booking() {
  echo "booking: booking-service is killed while it handles 50 orders"
  start_event booking 50
  hold_seats 0 49
  docker compose kill booking-service 2> /dev/null
  echo "   orders after the kill: $(order_summary)"
  [ "$(count_orders "'CONFIRMED'")" -lt 50 ] || fail "killed too late, proved nothing"
  local start=$SECONDS
  docker compose start booking-service 2> /dev/null
  wait_for_orders "'CONFIRMED'" 50
  echo "   RECOVERED: all 50 orders confirmed $((SECONDS - start))s after the start command"
  expect_stat sold 50
}

declines() {
  echo "declines: 30% of payments are declined"
  set_decline_rate 0.3
  start_event declines 50
  hold_seats 0 49
  wait_for_orders "'CONFIRMED','DECLINED'" 50
  echo "   orders: $(order_summary)"
  local confirmed seat token code=""
  confirmed=$(count_orders "'CONFIRMED'")
  [ "$confirmed" -gt 0 ] && [ "$confirmed" -lt 50 ] || fail "need both confirmed and declined orders"
  expect_stat sold "$confirmed"

  seat=$(booking_sql "SELECT seat_id FROM booking_order WHERE event_id = '$EVENT' AND status = 'DECLINED' LIMIT 1")
  token=$(admit second-buyer)
  for _ in $(seq 10); do # the release goes through Kafka
    code=$(try_hold "$seat" second-buyer "$token")
    [ "$code" = 200 ] && break
    sleep 1
  done
  [ "$code" = 200 ] || fail "the seat of a declined order was not freed within 10s (last answer: $code)"
  wait_for_orders "'CONFIRMED','DECLINED'" 51 # before the restart below, which makes the mock forget its payments
  set_decline_rate 0
}

redis_volume() {
  docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}' "$(docker compose ps -aq redis)"
}

redis() {
  echo "redis: Redis is killed and comes back empty"
  start_event redis 21
  hold_seats 0 9
  wait_for_orders "'CONFIRMED'" 10
  docker compose stop booking-service 2> /dev/null # so the next 10 stay held
  hold_seats 10 19

  local old_volume start token code=""
  old_volume=$(redis_volume)
  docker compose kill redis 2> /dev/null
  docker compose up -d --no-deps --force-recreate --renew-anon-volumes --wait redis 2> /dev/null
  start=$SECONDS
  [ "$(redis_volume)" != "$old_volume" ] || fail "Redis kept its data"
  docker volume rm "$old_volume" > /dev/null # Compose leaves the old one behind

  token=$(admit new-buyer)
  while [ $((SECONDS - start)) -lt 120 ]; do
    code=$(try_hold "${SEATS[20]}" new-buyer "$token")
    [ "$code" = 200 ] && break
    sleep 1
  done
  [ "$code" = 200 ] || fail "a free seat could not be held within 120s (last answer: $code)"
  echo "   RECOVERED: a free seat could be held $((SECONDS - start))s after Redis was ready"
  expect_taken "${SEATS[0]}" sold-seat-hunter
  expect_taken "${SEATS[10]}" held-seat-hunter

  docker compose start booking-service 2> /dev/null
  wait_for_orders "'CONFIRMED'" 21
  expect_stat sold 21
}

clean_up() { # also after a failure
  docker compose up -d --no-deps redis booking-service 2> /dev/null
  set_decline_rate 0
}

case "${1:-all}" in
  all) scenarios="booking declines redis" ;;
  booking | declines | redis) scenarios=$1 ;;
  *) fail "unknown scenario '$1'. Use booking, declines or redis" ;;
esac

trap clean_up EXIT
set_decline_rate 0
echo "Checking that nothing is wrong before we start"
wait_for_no_drift
for scenario in $scenarios; do
  "$scenario"
  expect_stat doubleHeld 0
  wait_for_no_drift # also the starting check for the next scenario
done
echo "Chaos test passed: $scenarios"
