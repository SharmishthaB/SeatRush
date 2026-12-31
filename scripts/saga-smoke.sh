#!/bin/bash
# End-to-end test of the booking saga on the running Compose stack. Exits non-zero on the first failure.
# Usage: bash scripts/saga-smoke.sh   (after docker compose up -d --build)
set -euo pipefail
cd "$(dirname "$0")/.."

INVENTORY=localhost:8081/api/inventory/events
QUEUE=localhost:8084/api/queue/events
BOOKING=localhost:8082/api/bookings
EVENT="smoke-$(date +%s)-$RANDOM" # a new concert each run, so old data can't affect the result

fail() { echo "FAIL: $*" >&2; exit 1; }

# Recreates payment-service with the given share of declined payments (0 to 1).
set_decline_rate() {
  PAYMENT_DECLINE_RATE=$1 docker compose up -d --no-deps payment-service 2>/dev/null || fail "can't restart payment-service"
}

# Prints the value of a text field in a JSON object.
field() { grep -o "\"$1\":\"[^\"]*\"" | cut -d'"' -f4; }

admit() { # user -> admission token
  local answer
  for _ in $(seq 30); do
    answer=$(curl -sSf --retry 20 --retry-delay 3 --retry-all-errors -X POST -H "X-User-Id: $1" "$QUEUE/$EVENT/join")
    if grep -q '"status":"ADMITTED"' <<< "$answer"; then field token <<< "$answer"; return; fi
    sleep 1
  done
  fail "$1 was not let in within 30s"
}

hold() { # seat, user -> response body
  local token
  token=$(admit "$2") || return 1
  curl -sSf -X POST -H "X-User-Id: $2" -H "Idempotency-Key: $EVENT-$2" -H "X-Admission-Token: $token" "$INVENTORY/$EVENT/seats/$1/hold"
}

wait_for_status() { # orderRef, user, expected status
  local status=""
  for _ in $(seq 60); do
    # A 404 is normal at first: the order appears once SeatHeld has gone through Kafka.
    status=$(curl -s -H "X-User-Id: $2" "$BOOKING/$1" | field status || true)
    [ "$status" = "$3" ] && return
    sleep 1
  done
  fail "order $1 is '${status:-not found}' after 60s, expected $3"
}

trap 'set_decline_rate 0' EXIT # also after a failure
set_decline_rate 0

seats=$(curl -sSf --retry 20 --retry-delay 3 --retry-all-errors -X POST "$INVENTORY/$EVENT/seed?seats=2" | grep -oE '[0-9a-f-]{36}')
seat1=$(sed -n 1p <<< "$seats")
seat2=$(sed -n 2p <<< "$seats")

echo "0. Nobody gets a seat without queueing"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "X-User-Id: mallory" -H "Idempotency-Key: $EVENT-mallory" "$INVENTORY/$EVENT/seats/$seat1/hold")
[ "$code" = 403 ] || fail "a hold without a token returned $code, expected 403"

echo "1. A paid order gets its seat"
order=$(hold "$seat1" alice | field orderRef)
wait_for_status "$order" alice CONFIRMED
curl -sSf "$INVENTORY/$EVENT/stats" | grep -q '"sold":1[,}]' || fail "stats don't show exactly 1 sold seat"

echo "2. A declined payment frees the seat"
set_decline_rate 1
order=$(hold "$seat2" bob | field orderRef)
wait_for_status "$order" bob DECLINED
# The hold itself would last 5 minutes, so getting the seat within 10s proves it was released.
for _ in $(seq 10); do
  if hold "$seat2" carol > /dev/null 2>&1; then echo "Saga smoke test passed"; exit 0; fi
  sleep 1
done
fail "the seat of a declined order was not freed within 10s"
