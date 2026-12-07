// Flash-sale load test for the MySQL-lock baseline (Task 4).
// Open workload model: requests arrive at a set rate whether or not the server keeps up.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://baseline-service:8080';
const SEATS = 500;
const PEAK_RATE = Number(__ENV.PEAK_RATE || 5000);

// 409 (seat taken / limit hit) is a correct answer under contention, not a failure.
http.setResponseCallback(http.expectedStatuses(200, 409));

const sold = new Counter('purchases_200');
const taken = new Counter('purchases_409');
const busy = new Counter('purchases_503');

export const options = {
  scenarios: {
    flash_sale: {
      executor: 'ramping-arrival-rate',
      startRate: 0,
      timeUnit: '1s',
      stages: [{ target: PEAK_RATE, duration: '60s' }],
      preAllocatedVUs: 500,
      maxVUs: 5000,
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    checks: ['rate==1.0'], // the oversold check in teardown must pass
  },
};

export function setup() {
  const eventId = `loadtest-${Date.now()}`; // fresh event every run
  const res = http.post(`${BASE}/api/baseline/events/${eventId}/seed?seats=${SEATS}`);
  if (res.status !== 200) throw new Error(`seed failed: ${res.status} ${res.body}`);
  return { eventId, seatIds: res.json() };
}

export default function (data) {
  const seatId = data.seatIds[Math.floor(Math.random() * data.seatIds.length)];
  // Unique per iteration: every request is a distinct buyer making a first attempt.
  const id = `${__VU}-${__ITER}-${Math.random().toString(36).slice(2)}`;
  const res = http.post(
    `${BASE}/api/baseline/events/${data.eventId}/seats/${seatId}/purchase`,
    null,
    { headers: { 'X-User-Id': `user-${id}`, 'Idempotency-Key': `key-${id}` } },
  );
  if (res.status === 200) sold.add(1);
  else if (res.status === 409) taken.add(1);
  else if (res.status === 503) busy.add(1);
}

export function teardown(data) {
  const stats = http.get(`${BASE}/api/baseline/events/${data.eventId}/stats`).json();
  console.log(`stats: ${JSON.stringify(stats)}`);
  check(stats, {
    'oversold is 0': (s) => s.oversold === 0,
    // Exactly SEATS: fewer means purchases broke (e.g. all 500s), more means oversold.
    'all seats sold exactly once': (s) => s.sold === SEATS,
  });
}
