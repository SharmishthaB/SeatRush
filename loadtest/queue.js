// Fairness test for the waiting room. For every buyer: extra wait = real wait - place / rate.
// Below zero means let in early, far above the polling interval means forgotten.
// Some buyers refresh constantly, and queue-jumpers try to hold seats without a valid token.
import http from 'k6/http';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { signToken } from './token.js';

const SEATS = 500;
const TRIES = 10;
const GIVE_UP_MS = 180000;
const BUYERS = Number(__ENV.BUYERS || 5000);
const ARRIVAL_SECONDS = Number(__ENV.ARRIVAL_SECONDS || 10);
const RATE = Number(__ENV.RATE || 100); // must match ADMIT_PER_SECOND of the running service
const REFRESHERS = Number(__ENV.REFRESHERS || 0.02); // share of buyers who join again every 0.2s
const JUMPERS_PER_SECOND = Number(__ENV.JUMPERS_PER_SECOND || 200);
const QUEUE = `${__ENV.QUEUE_URL || 'http://waiting-room-service:8084'}/api/queue/events`;
const INVENTORY = `${__ENV.INVENTORY_URL || 'http://inventory-service:8081'}/api/inventory/events`;

http.setResponseCallback(http.expectedStatuses(200, 403, 409));

const extraWait = new Trend('extra_wait_ms');
const waitingAfterTurn = new Trend('waiting_after_turn_ms'); // above 0: the queue itself was late, not the reply or the polling
const queueWait = new Trend('queue_wait', true);
const pollDuration = new Trend('poll_duration', true); // joins and status requests
const holdDuration = new Trend('hold_duration', true);
const pollErrors = new Counter('poll_errors');
const holdErrors = new Counter('hold_errors');
const rateLimited = new Counter('rate_limited');
const gaveUp = new Counter('gave_up');
const started = new Counter('buyers_started');
const admissions = new Counter('admissions');
const seatsHeld = new Counter('seats_held');
const jumpersRefused = new Counter('jumper_403');
const jumpersNotRefused = new Counter('jumper_not_403');

export const options = {
  scenarios: {
    buyers: {
      executor: 'constant-arrival-rate',
      rate: BUYERS,
      timeUnit: `${ARRIVAL_SECONDS}s`,
      duration: `${ARRIVAL_SECONDS}s`,
      preAllocatedVUs: BUYERS, // every buyer can be waiting at the same time
      gracefulStop: '200s',
      exec: 'buyer',
    },
    jumpers: {
      executor: 'constant-arrival-rate',
      rate: JUMPERS_PER_SECOND,
      timeUnit: '1s',
      duration: `${Math.ceil(BUYERS / RATE)}s`, // about as long as the queue lasts
      preAllocatedVUs: 400,
      exec: 'jumper',
    },
  },
  summaryTrendStats: ['min', 'med', 'p(99)', 'max'],
  thresholds: {
    // Only "not early" is checked here. The maximum also contains polling and slow replies, so it is reported, not judged (decision 031).
    'extra_wait_ms{kind:normal}': ['min>-100'],
    'extra_wait_ms{kind:refresher}': ['min>-100'],
    waiting_after_turn_ms: ['max<100'], // nobody is told to wait after their turn
    gave_up: ['count==0'],
    rate_limited: ['count==0'],
    jumper_403: ['count>0'],
    jumper_not_403: ['count==0'],
    checks: ['rate==1.0'], // doubleHeld
  },
};

export function setup() {
  const eventId = `queue-${Date.now()}`; // fresh event every run
  const res = http.post(`${INVENTORY}/${eventId}/seed?seats=${SEATS}`);
  if (res.status !== 200) throw new Error(`seed failed: ${res.status} ${res.body}`);
  return { eventId, seatIds: res.json() };
}

export function buyer(data) {
  const number = exec.scenario.iterationInTest;
  const user = `user-${number}`;
  const refresher = number % Math.round(1 / REFRESHERS) === 0;
  const token = waitForTurn(data.eventId, user, refresher);
  if (!token) {
    gaveUp.add(1);
    return;
  }
  for (let attempt = 1; attempt <= TRIES; attempt++) {
    if (attempt > 1) sleep(1);
    const res = hold(data, user, `${data.eventId}-${user}-${attempt}`, token);
    holdDuration.add(res.timings.duration);
    if (res.status === 200) {
      seatsHeld.add(1);
      return;
    }
    if (res.status === 429) rateLimited.add(1);
    else if (res.status !== 409) holdErrors.add(1);
  }
}

/** Joins and asks until let in. Returns the token, or null after GIVE_UP_MS. */
function waitForTurn(eventId, user, refresher) {
  const headers = { 'X-User-Id': user };
  const deadline = Date.now() + GIVE_UP_MS;
  started.add(1);
  let joinedAt = null;
  let joinAnsweredAt = null;
  let previousReply = 0;
  let place = null;
  while (Date.now() < deadline) {
    const sentAt = Date.now();
    const res = joinedAt === null || refresher
      ? http.post(`${QUEUE}/${eventId}/join`, null, { headers })
      : http.get(`${QUEUE}/${eventId}/status`, { headers });
    pollDuration.add(res.timings.duration);
    if (res.status !== 200) {
      if (res.status === 429) rateLimited.add(1);
      else pollErrors.add(1);
      sleep(refresher ? 0.2 : 2);
      continue;
    }
    const answer = res.json();
    if (joinedAt === null) {
      joinedAt = sentAt;
      joinAnsweredAt = Date.now();
      place = answer.position || 0;
    }
    if (answer.status === 'ADMITTED') {
      const now = Date.now();
      queueWait.add(now - joinedAt);
      const late = now - joinedAt - (place / RATE) * 1000;
      extraWait.add(late, { kind: refresher ? 'refresher' : 'normal' });
      admissions.add(1);
      console.log(`admitted ${now}`); // counted per 10 seconds afterwards, see README.md
      if (late > 3000) console.log(`late by ${Math.round(late)}ms, last two replies took ${Math.round(previousReply)}ms and ${Math.round(res.timings.duration)}ms`);
      return answer.token;
    }
    // Asked this long after joining and still told to wait: compare that with when the turn was due.
    waitingAfterTurn.add(sentAt - joinAnsweredAt - (place / RATE) * 1000);
    previousReply = res.timings.duration;
    sleep(refresher ? 0.2 : answer.retryAfterSeconds);
  }
  return null;
}

/** Half send no token, half send one signed with a wrong secret. */
export function jumper(data) {
  const number = exec.scenario.iterationInTest;
  const user = `jumper-${number}`;
  const token = number % 2 === 0 ? null : signToken(data.eventId, user, Date.now() + 60000, 'a-wrong-secret-of-at-least-32-bytes');
  const res = hold(data, user, `${data.eventId}-${user}`, token);
  if (res.status === 403) jumpersRefused.add(1);
  else jumpersNotRefused.add(1);
}

function hold(data, user, key, token) {
  const seatId = data.seatIds[Math.floor(Math.random() * data.seatIds.length)];
  const headers = { 'X-User-Id': user, 'Idempotency-Key': key };
  if (token) headers['X-Admission-Token'] = token;
  return http.post(`${INVENTORY}/${data.eventId}/seats/${seatId}/hold`, null, { headers });
}

export function teardown(data) {
  const res = http.get(`${INVENTORY}/${data.eventId}/stats`);
  if (res.status !== 200) throw new Error(`stats failed: ${res.status} ${res.body}`);
  console.log(`stats: ${JSON.stringify(res.json())}`);
  check(res.json(), { 'doubleHeld is 0': (s) => s.doubleHeld === 0 });
}
