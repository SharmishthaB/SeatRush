// Flash-sale load test. SERVICE=baseline (default, MySQL locks) or SERVICE=inventory (Redis claim).
// Both get the same load; only the URLs and the final correctness check differ.
// Open workload model: requests arrive at a set rate whether or not the server keeps up.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { signToken } from './token.js';

const SEATS = 500;
const SERVICES = {
  baseline: {
    baseUrl: 'http://baseline-service:8080',
    action: 'purchase',
    // Exactly SEATS: fewer means purchases broke (e.g. all 500s), more means oversold.
    checks: {
      'oversold is 0': (s) => s.oversold === 0,
      'all seats sold exactly once': (s) => s.sold === SEATS,
    },
  },
  inventory: {
    baseUrl: 'http://inventory-service:8081',
    action: 'hold',
    // held counts Redis, holdRows counts MySQL: both must be exactly SEATS, so the stores agree.
    checks: {
      'doubleHeld is 0': (s) => s.doubleHeld === 0,
      'all seats held in Redis': (s) => s.held === SEATS,
      'one MySQL hold row per seat': (s) => s.holdRows === SEATS,
    },
  },
};
const SERVICE = __ENV.SERVICE || 'baseline';
const target = SERVICES[SERVICE];
if (!target) throw new Error(`SERVICE must be one of: ${Object.keys(SERVICES).join(', ')}`);
const API = `${__ENV.BASE_URL || target.baseUrl}/api/${SERVICE}`;
const PEAK_RATE = Number(__ENV.PEAK_RATE || 5000);

// 409 (seat taken / limit hit) is a correct answer under contention, not a failure.
http.setResponseCallback(http.expectedStatuses(200, 409));

const ok = new Counter('responses_200');
const taken = new Counter('responses_409');
const busy = new Counter('responses_503');
const other = new Counter('responses_other'); // timeouts, 500s: anything unexpected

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
    checks: ['rate==1.0'], // the correctness checks in teardown must pass
  },
};

export function setup() {
  const eventId = `loadtest-${Date.now()}`; // fresh event every run
  const res = http.post(`${API}/events/${eventId}/seed?seats=${SEATS}`);
  if (res.status !== 200) throw new Error(`seed failed: ${res.status} ${res.body}`);
  return { eventId, seatIds: res.json() };
}

export default function (data) {
  const seatId = data.seatIds[Math.floor(Math.random() * data.seatIds.length)];
  // Unique per iteration: every request is a distinct buyer making a first attempt.
  const id = `${__VU}-${__ITER}-${Math.random().toString(36).slice(2)}`;
  const headers = { 'X-User-Id': `user-${id}`, 'Idempotency-Key': `key-${id}` };
  // Holds need an admission token since M5. The baseline has no waiting room.
  if (SERVICE === 'inventory') headers['X-Admission-Token'] = signToken(data.eventId, `user-${id}`, Date.now() + 60000);
  const res = http.post(
    `${API}/events/${data.eventId}/seats/${seatId}/${target.action}`,
    null,
    { headers },
  );
  if (res.status === 200) ok.add(1);
  else if (res.status === 409) taken.add(1);
  else if (res.status === 503) busy.add(1);
  else other.add(1);
}

export function teardown(data) {
  const stats = http.get(`${API}/events/${data.eventId}/stats`).json();
  console.log(`stats: ${JSON.stringify(stats)}`);
  check(stats, target.checks);
}
