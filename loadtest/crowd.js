// Crowd test for holds: a fixed crowd arrives within seconds and skips the waiting room, with tokens signed here. A buyer who gets no seat
// tries another one a second later, up to TRIES times, so demand stays high after the first rush.
// Open workload model: buyers arrive on schedule however slow the server is.
import http from 'k6/http';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { signToken } from './token.js';

const SEATS = 500;
const BUYERS = Number(__ENV.BUYERS || 5000);
const ARRIVAL_SECONDS = Number(__ENV.ARRIVAL_SECONDS || 10);
const TRIES = Number(__ENV.TRIES || 10);
const VUS = Number(__ENV.VUS || 5000); // buyers active at once; k6 reports dropped_iterations if this is too low
const API = `${__ENV.BASE_URL || 'http://inventory-service:8081'}/api/inventory`;

// 409 (seat taken) is a correct answer under contention, not a failure.
http.setResponseCallback(http.expectedStatuses(200, 409));

const ok = new Counter('responses_200');
const taken = new Counter('responses_409');
const busy = new Counter('responses_503');
const other = new Counter('responses_other'); // timeouts, 500s: anything unexpected
const holdDuration = new Trend('hold_duration', true);
const buyersWithoutSeat = new Counter('buyers_without_seat');
const lastHoldAt = new Trend('last_hold_at', true); // read "max": when the last successful hold came back

export const options = {
  scenarios: {
    crowd: {
      executor: 'constant-arrival-rate',
      rate: BUYERS,
      timeUnit: `${ARRIVAL_SECONDS}s`,
      duration: `${ARRIVAL_SECONDS}s`,
      preAllocatedVUs: VUS,
      gracefulStop: '180s', // let buyers use all their tries; slow replies are part of the result
    },
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    checks: ['rate==1.0'], // only doubleHeld: overload is an expected result here
  },
};

export function setup() {
  const eventId = `crowd-${Date.now()}`; // fresh event every run
  const res = http.post(`${API}/events/${eventId}/seed?seats=${SEATS}`);
  if (res.status !== 200) throw new Error(`seed failed: ${res.status} ${res.body}`);
  return { eventId, seatIds: res.json() };
}

export default function (data) {
  const buyer = exec.scenario.iterationInTest; // unique per buyer; the event is new every run
  for (let attempt = 1; attempt <= TRIES; attempt++) {
    if (attempt > 1) sleep(1);
    if (tryHold(data, buyer, attempt)) return;
  }
  buyersWithoutSeat.add(1);
}

function tryHold(data, buyer, attempt) {
  const user = `user-${buyer}`;
  const seatId = data.seatIds[Math.floor(Math.random() * data.seatIds.length)];
  const res = http.post(
    `${API}/events/${data.eventId}/seats/${seatId}/hold`,
    null,
    // A new key per attempt: another seat is a different request.
    {
      headers: {
        'X-User-Id': user,
        'Idempotency-Key': `${data.eventId}-${buyer}-${attempt}`,
        'X-Admission-Token': signToken(data.eventId, user, Date.now() + 60000),
      },
    },
  );
  holdDuration.add(res.timings.duration);
  if (res.status === 200) {
    ok.add(1);
    lastHoldAt.add(Date.now() - exec.scenario.startTime);
  } else if (res.status === 409) taken.add(1);
  else if (res.status === 503) busy.add(1);
  else other.add(1);
  return res.status === 200;
}

export function teardown(data) {
  const res = http.get(`${API}/events/${data.eventId}/stats`);
  if (res.status !== 200) throw new Error(`stats failed: ${res.status} ${res.body}`);
  const stats = res.json();
  // Stranded: held in Redis but never saved in MySQL, so nobody can buy the seat until the hold expires.
  console.log(`stats: ${JSON.stringify(stats)} stranded: ${stats.held - stats.holdRows}`);
  check(stats, { 'doubleHeld is 0': (s) => s.doubleHeld === 0 });
}
