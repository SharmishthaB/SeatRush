# Helpers for saga-smoke.sh and chaos.sh. The script that sources this sets EVENT.

INVENTORY=localhost:8081/api/inventory/events
QUEUE=localhost:8084/api/queue/events
BOOKING=localhost:8082/api/bookings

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
