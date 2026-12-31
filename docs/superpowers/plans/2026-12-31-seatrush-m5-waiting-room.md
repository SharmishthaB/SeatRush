# SeatRush M5: Waiting Room Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let buyers into the seat sale in arrival order and at a set rate, and measure that the queue is fair.

**Architecture:** `waiting-room-service` hands out ticket numbers from Redis and gives admitted buyers a signed token. `inventory-service` checks the token before touching Redis or MySQL. Both share the token and rate-limit code through a small `admission` module.

**Tech Stack:** Java 25, Spring Boot 4.2.0, Spring Data Redis, Redis 7.4 (Lua), JDK `javax.crypto`, Testcontainers, k6. No new outside libraries.

**Spec:** `docs/superpowers/specs/2026-12-31-seatrush-m5-waiting-room-design.md`. Read it first. Decisions 025-028 and 030.

**Teaching approach:** one task at a time. Before each task, explain in plain language what it builds and why, define new terms once, then pause for questions.

## Global Constraints
- Packages: `dev.seatrush.admission` (module `admission`), `dev.seatrush.waitingroom` (port 8084, Redis only).
- Admission rate 100 buyers/s (a choice, explained in the spec). Polling every 2s. Admitted ticket and token last 5 minutes; waiting ticket 1h after the last poll (changed in the final review to 5 minutes after the turn, bug 026); queue 24h after last use.
- Limits per 10s: 500 per IP address (waiting room), 10 per user and event (hold).
- Input: `eventId` 1-36 characters, `X-User-Id` 1-64, as in `HoldController`.
- `ADMISSION_SECRET` comes from the environment, at least 32 bytes, never logged or printed.
- `X-Forwarded-For` is ignored.
- Virtual threads on, Redis timeout 2s, as in inventory-service. Compose ports on 127.0.0.1.
- **Commit only when the user asks.** "Ask to commit" steps suggest a message. Never use `docs:` and never credit Claude.
- Devlog, `learnings.md` and `qa.md` are updated in the same turn as the event.
- Load tests: laptop on mains power, heavy apps closed, one run at a time. Record power state, CPU speed and free RAM. Only measured numbers go in `docs/metrics.md`. Never claim that the queue prevents overload.
- Run commands from the repository root, with Docker Desktop running.

## Review Focus
1. A user ID with dots or colons (`a.b:c`) → its token works, and never matches another user or event. (Task 2, `separatorsInIdsAreSafe`)
2. An admission rate that doesn't divide evenly, such as 300/s, with constant polling → turns are not lost to rounding. (Task 3, `frequentPollingLosesNoTurns`)
3. Two concerts on sale at once → one queue doesn't move the other. (Task 3, `eventsHaveSeparateQueues`)
4. An admitted buyer comes back after the ticket ran out → status is 404, and joining puts them at the back. (Task 3, `expiredTicketRejoinsAtTheBack`)
5. Redis freezes → the waiting room answers 503 within a few seconds instead of hanging. (Task 3, `frozenRedisReturns503Quickly`)

## Files
| Where | Files |
|---|---|
| `admission/` (new) | `AdmissionTokens`, `RateLimiter`, `RateLimitedException`, `AdmissionConfig`, `redis/rate-limit.lua` |
| `waiting-room-service/` (new) | `WaitingRoomApplication`, `QueueController`, `WaitingRoom`, `Place`, `ApiErrors`, `redis/queue.lua`, `application.yml`, `Dockerfile` |
| `inventory-service/` | change `HoldController`, `ApiErrors`, `InventoryApplication`, `application.yml`, `pom.xml`; test helper `InventoryApi` |
| `loadtest/` | new `queue.js`, `token.js`; `crowd.js` and `flash-sale.js` send a token; `README.md` |
| Stack | `pom.xml`, `docker-compose.yml`, `.env.example`, `ci.yml`, `scripts/saga-smoke.sh` |

---

### Task 1: Check that the crowd overloads holds (done; the answer was no)

It produced `loadtest/crowd.js` and `loadtest/limits.yml`, found bugs 020-024, and changed the goal of M5 (decision 030). Results: `docs/metrics.md`.

- [x] **Step 1:** Load test and CPU limit written, then extended with retrying buyers.
- [x] **Step 2:** Bugs 020-024 fixed; 142 tests pass.
- [x] **Step 3:** Overload check: 0 of 3 measured runs overloaded. Goal changed.
- [x] **Step 4:** Commit (the user chose four commits; originally planned as):
  1. `test: add crowd load test with a CPU limit`
  2. `fix: give virtual threads 16 carriers and add health checks` (bug 020)
  3. `fix: turn losing buyers away before MySQL` (bug 021)
  4. `fix: free seats held in Redis but never saved` (bug 022)
  5. `fix: log errors the payment worker missed` (bug 023)
  6. `fix: retry seat commands for as long as a hold lasts` (bug 024)
  7. `chore: plan the waiting room` (spec, plan, decisions 025-028 and 030)

### Task 2: `admission` module: token and rate limit

**Explain first:** hash vs HMAC vs encryption (the token can be read by anyone, but not changed); constant-time comparison; fixed window.

**Files:** create `admission/` (`pom.xml` with `spring-boot-starter-data-redis`; test scope `spring-boot-starter-test`, `spring-boot-testcontainers`; Failsafe plugin); add the module to `pom.xml`. Tests: `AdmissionTokensTest`, `RateLimiterIT`.

**Interfaces, produces:**
- `AdmissionTokens(String secret, Clock clock)`: throws `IllegalArgumentException` if the secret is null or under 32 UTF-8 bytes. The message names `ADMISSION_SECRET` but never shows the value.
- `String AdmissionTokens.issue(String eventId, String userId, Instant expiresAt)` → `b64url(eventId).b64url(userId).<epoch millis>.b64url(HMAC-SHA256 of the first three parts, dots included)`, without padding.
- `boolean AdmissionTokens.isValid(String token, String eventId, String userId)`: false for null, broken text, a wrong signature (compared with `MessageDigest.isEqual`), another user or event, or once the clock reaches the expiry. Never throws.
- `void RateLimiter.check(String name, String who, int limit)`: throws `RateLimitedException` for the request over the limit. Key `rate:<name>:<who>`. `rate-limit.lua` runs `INCR`, and `PEXPIRE 10000` when the count is 1, so the window starts at the first request.
- `AdmissionConfig`: beans for both classes, secret from `seatrush.admission.secret`. Services use `@Import(AdmissionConfig.class)`.

- [x] **Step 1:** Write `AdmissionTokensTest` with a fixed clock:
  - `issuedTokenIsValid`.
  - `changedPartIsInvalid`: parameterized over event, user, expiry and signature.
  - `tokenForOtherUserOrEventIsInvalid`.
  - `tokenFromOtherSecretIsInvalid`.
  - `expiredTokenIsInvalid`: valid 1ms before the expiry, invalid at it.
  - `brokenTextIsInvalid`: null, `""`, `"..."`, `"a.b.c"`, `"%%.%%.x.%%"` → false, no exception.
  - `separatorsInIdsAreSafe`: a token for event `e.1`, user `a.b:c` is valid for exactly that pair, and invalid for event `e`, user `1.a.b:c`.
  - `shortSecretIsRefused`: 31 bytes throws, and the message doesn't contain the secret.
- [x] **Step 2:** Write `RateLimiterIT` against a `redis:7.4` container:
  - `requestOverLimitIsRefused`: limit 3 → the 4th call throws.
  - `nextWindowAllowsAgain`: over the limit, then expire the key with `PEXPIRE 1` → allowed.
  - `usersDoNotShareALimit`.
  - `counterAlwaysExpires`: TTL is between 1 and 10,000 ms after the first and the second call.
- [x] **Step 3:** `.\mvnw.cmd -B -pl admission -am verify` → fails to compile.
- [x] **Step 4:** Implement.
- [x] **Step 5:** Same command → passes. Report the counts.
- [x] **Step 6:** Ask to commit: `feat: signed admission token and Redis rate limiter`.

### Task 3: waiting-room-service

**Explain first:** the bakery counter; working out turns from time passed instead of a scheduled job; why unused turns must not be saved up.

**Files:** create `waiting-room-service/` (`pom.xml`: `admission`, webmvc, data-redis; same test libraries as Task 2; Dockerfile, including the 16 carriers from bug 020, and plugins as in payment-service); add the module to `pom.xml`. Put a test secret in `src/test/resources/config/application.yml`. Tests: `WaitingRoomIT`, `QueueApiIT`, `QueueRateLimitIT`.

**Interfaces:**
- Consumes: `AdmissionTokens.issue`, `RateLimiter.check`, `AdmissionConfig`.
- Produces:
  - `record Place(long position, Instant ticketExpiresAt)` with `boolean admitted()` (position 0).
  - `Place WaitingRoom.join(String eventId, String userId)`; `Optional<Place> WaitingRoom.status(String eventId, String userId)` (empty = no ticket).
  - `POST /api/queue/events/{eventId}/join`, `GET /api/queue/events/{eventId}/status`, header `X-User-Id`:
    - 200 `{"status":"WAITING","position":812,"retryAfterSeconds":2}`
    - 200 `{"status":"ADMITTED","token":"...","expiresAt":"..."}`
    - 404 `NOT_IN_QUEUE`, 400 `BAD_REQUEST`, 429 `RATE_LIMITED`, 503 `UNAVAILABLE`, in the usual `{"error": ...}` form.
  - Settings: `seatrush.queue.admit-per-second` (100; under 1 fails at startup), `seatrush.rate-limit.per-ip` (500), `seatrush.admission.secret: ${ADMISSION_SECRET:}`.
- The limit check runs first, with name `queue` and `request.getRemoteAddr()`.

`queue.lua` (KEYS: `queue:{eventId}`, `ticket:{eventId}:{userId}`; the first pair of braces is the Redis hash tag, as in decision 016. ARGV: rate, join 1/0, waiting TTL, admitted TTL and queue TTL in ms). Returns `{position, ticketExpiresAtMillis}`, or `{-1, 0}` without a ticket:
```lua
local rate = tonumber(ARGV[1])
local time = redis.call('TIME') -- Redis's clock, so every instance agrees
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local q = redis.call('HMGET', KEYS[1], 'issued', 'serving', 'updatedAt')
local issued, serving = tonumber(q[1]) or 0, tonumber(q[2]) or 0
local updatedAt = tonumber(q[3]) or now

local turns = math.max(0, math.floor((now - updatedAt) * rate / 1000))
if serving + turns >= issued then
    serving, updatedAt = issued, now -- nobody waiting: unused turns are not saved up
else
    serving, updatedAt = serving + turns, updatedAt + turns * 1000 / rate -- keep the unfinished part of a turn
end

local ticket = tonumber(redis.call('GET', KEYS[2]) or '')
if not ticket and ARGV[2] == '1' then
    issued = issued + 1
    ticket = issued
    redis.call('SET', KEYS[2], ticket)
end
redis.call('HSET', KEYS[1], 'issued', issued, 'serving', serving, 'updatedAt', string.format('%.3f', updatedAt))
redis.call('PEXPIRE', KEYS[1], ARGV[5])
if not ticket then return {-1, 0} end

if ticket > serving then
    redis.call('PEXPIRE', KEYS[2], ARGV[3])
elseif redis.call('PTTL', KEYS[2]) > tonumber(ARGV[4]) then
    redis.call('PEXPIRE', KEYS[2], ARGV[4]) -- first time seen as admitted; later polls don't extend it
end
return {math.max(0, ticket - serving), redis.call('PEXPIRETIME', KEYS[2])}
```

- [x] **Step 1:** Write `WaitingRoomIT`. Tests move time by setting `updatedAt` in the queue hash back, not by sleeping. To stop real time from interfering, use rate 1/s unless the test names another:
  - `placesFollowArrivalOrder`: three joins → positions 1, 2, 3.
  - `joiningAgainKeepsThePlace`: joining twice gives the same place, and the next user is right behind.
  - `parallelJoinsGetDifferentNumbers`: 1,000 parallel joins → the ticket keys hold 1,000 different numbers, 1 to 1,000.
  - `admitsAtTheSetRate`: rate 100, 1,000 joined, 1s passes → `serving` is 100, plus at most the real time the test took.
  - `frequentPollingLosesNoTurns`: rate 300, 1,000 joined, then 200 steps of 5ms (1.5 turns) with a poll after each → at most 1 turn fewer than the exact time passed allows.
  - `quietTimeSavesUpNoTurns`: everyone admitted, 1h passes, 100 users join → positions 1 to 100.
  - `pollingDoesNotExtendAnAdmittedTicket`: two polls after admission → same `ticketExpiresAt`, at most 5 minutes ahead.
  - `expiredTicketRejoinsAtTheBack`: delete an admitted ticket key → status is empty; joining gives the last place.
  - `eventsHaveSeparateQueues`: 10 join event A, 1 joins event B → position 1 in B.
- [x] **Step 2:** Write `QueueApiIT` over HTTP: `waitingThenAdmittedWithValidToken` (token passes `AdmissionTokens.isValid`, `expiresAt` equals the ticket's expiry), `statusWithoutTicketIs404`, `missingOrLongUserIs400`, `longEventIdIs400`, `ticketFromFakeEventCannotSkipTheQueue` (bug 025), `frozenRedisReturns503Quickly` (pause the container as in `HoldApiIT`; answer in under 10s). `QueueRateLimitIT`, with `per-ip=3`: the 4th request gets 429, even with another user ID and a made-up `X-Forwarded-For`.
- [x] **Step 3:** `.\mvnw.cmd -B -pl waiting-room-service -am verify` → fails.
- [x] **Step 4:** Implement. Map Redis errors to 503 as in inventory's `ApiErrors`.
- [x] **Step 5:** Same command → passes. Then remove the `serving + turns >= issued` branch, watch `quietTimeSavesUpNoTurns` fail, and restore it.
- [x] **Step 6:** Log what the Lua script taught us in `learnings.md`. Ask to commit: `feat: waiting-room-service with a ticket counter`.

### Task 4: Holds need a token, on the whole stack

**Explain first:** why the check comes before Redis and MySQL; what each of 400, 403 and 429 tells the client.

**Files:** the inventory and stack files in the table above. Tests: extend `HoldApiIT`; test secret in `inventory-service/src/test/resources/config/application.yml`.

**Interfaces:**
- Consumes: `AdmissionTokens.isValid`, `RateLimiter.check`, `AdmissionConfig`, Task 3's HTTP API.
- Produces: `POST .../hold` also reads `X-Admission-Token`. Order of checks: missing headers and lengths (400), token (403 `ADMISSION_REQUIRED`), limit (429 `RATE_LIMITED`), then `HoldService` as before. The limit uses name `hold`, who `{<eventId>}:<userId>`, setting `seatrush.rate-limit.per-user` (10).
- Test helper: `InventoryApi` takes an `AdmissionTokens` and adds a valid token to every `hold(...)`, so existing tests keep their calls. New `holdWithToken(eventId, seatId, userId, key, token)` sends the given token, or none if null.

- [x] **Step 1:** Update `InventoryApi` and everything that creates it. Add to `HoldApiIT`:
  - `badTokenIs403AndTouchesNothing`: parameterized over no token, broken text, expired, another user's, another event's → 403, no Redis hold, `HoldRepository` spy never called.
  - `badTokenIs403EvenWhenRedisIsFrozen`: Redis paused, no token → 403. This proves the check comes first.
  - `eleventhHoldInTenSecondsIs429`: 11 requests by one user → the 11th is 429; another user still gets an answer from the hold logic.
- [x] **Step 2:** `.\mvnw.cmd -B -pl inventory-service -am verify` → the new tests fail.
- [x] **Step 3:** Implement. Same command → all pass, including the existing hold tests.
- [x] **Step 4:** Compose: add waiting-room-service (port 8084, the same health check as the other services, `SPRING_DATA_REDIS_HOST: redis`, `ADMISSION_SECRET: ${ADMISSION_SECRET:?set ADMISSION_SECRET in .env}`, `SEATRUSH_QUEUE_ADMIT_PER_SECOND: ${ADMIT_PER_SECOND:-100}`, `SEATRUSH_RATE_LIMIT_PER_IP: ${RATE_LIMIT_PER_IP:-500}`, waits for healthy Redis). Give inventory-service the same secret. Add a placeholder of at least 32 characters to `.env.example`. Tell the user that their `.env` needs a new line, and offer to add a random value without printing it.
- [x] **Step 5:** `scripts/saga-smoke.sh`: `hold` first joins and polls until `ADMITTED` (at most 30s), then sends the token. New first check: a hold without a token gets 403.
- [x] **Step 6:** `.\mvnw.cmd -B -T2 verify`, then `docker compose up -d --build --wait`, then `bash scripts/saga-smoke.sh` → exit 0. CI needs no new step, because it copies `.env.example` and runs the same script; check that `ci.yml` still matches.
- [x] **Step 7:** Update `README.md` (service, API, the "buy a seat" commands), `docs/architecture.md`, and `CLAUDE.md` (modules). Mark decisions 025-028 as built. The README also has the user's own uncommitted rewrite: keep it.
- [x] **Step 8:** Ask to commit: `feat: require an admission token to hold a seat`. Ask first how to handle the uncommitted README rewrite.

### Task 5: Measure fairness

**Explain first:** what "fair" means as a number (extra wait = real wait - place / rate); why polling blurs it by up to 2s; why we don't claim overload protection.

**Files:** create `loadtest/queue.js`, `loadtest/token.js`; modify `loadtest/crowd.js`, `loadtest/flash-sale.js`, `loadtest/README.md`, `docs/metrics.md`, `README.md`, `docs/known-limitations.md`, `docs/interview/qa.md`, `docs/interview/resume-bullets.md`.

**Interfaces, produces:**
- `token.js`: `signToken(eventId, userId, expiresAtMillis)` in the format from Task 2 (`k6/crypto` HMAC with `base64rawurl`), reading `ADMISSION_SECRET`. `crowd.js` and `flash-sale.js` (`SERVICE=inventory`) use it, because every hold now needs a token. `crowd.js` loses its `MODE` setting.
- `queue.js` settings: `BUYERS` (5000), `ARRIVAL_SECONDS` (10), `RATE` (100; must match `ADMIT_PER_SECOND`), `REFRESHERS` (0.02), `JUMPERS_PER_SECOND` (200).
  - Buyer: join and note the place and time; poll every `retryAfterSeconds`; once admitted, up to 10 holds on random seats, 1s apart. Gives up after 180s, which counts as a failure.
  - Refresher: the same, but calls `join` every 0.2s instead of polling.
  - Queue-jumper: a separate scenario; half send no token, half a token signed with a wrong secret.
- Metrics: `extra_wait_ms` tagged `kind=normal|refresher`, `queue_wait`, `poll_duration`, `hold_duration`, `jumper_not_403`, `gave_up`, `rate_limited`. Each admission logs its second, so the busiest 10s can be counted.
- The place is 1 for the next buyer in line, so expected wait = place / rate.
- Thresholds, so k6 fails by itself: `extra_wait_ms` min > -100 for each kind; `waiting_after_turn_ms` max < 100 (decision 031; it was `extra_wait_ms` max < 3000, which failed); `jumper_not_403`, `gave_up` and `rate_limited` are 0; `doubleHeld` is 0.
- Start the stack with `RATE_LIMIT_PER_IP=1000000`. The secret reaches k6 through `--env-file .env`.

- [x] **Step 1:** Write `token.js` and switch both older scripts to it. `crowd.js` with `BUYERS=100` → no 403.
- [x] **Step 2:** Write `queue.js`. Try it with `BUYERS=200` → all thresholds pass.
- [x] **Step 3:** Prove the test can fail: run it with `RATE=50` while the server admits 100/s → the "early" threshold fails.
- [x] **Step 4:** One discarded warm-up, then two measured runs with the defaults. Count the most admissions in any 10s → at most 1,200.
- [x] **Step 5:** Restart check: `docker compose restart waiting-room-service` about 20s into a run → nobody gets in early and `gave_up` is 0. Failed polls during the restart are expected and counted.
- [x] **Step 6:** Record everything in `docs/metrics.md`, with the caveats from the spec. If a claim fails, say so and fix it before writing any bullet.
- [x] **Step 7:** Start the stack normally and run `bash scripts/saga-smoke.sh` → exit 0.
- [x] **Step 8:** Update the docs in **Files**. Known limitations: wasted turns, shared IP addresses, bots with many addresses, frequent pollers notice their turn sooner, tokens that can't be cancelled, one shared Redis, and nobody is told when seats sell out. The resume bullet uses only measured numbers and doesn't mention overload.
- [x] **Step 9:** Ask to commit: `test: measure waiting room fairness`. Pushing is a separate question.

### Final review

- [x] **Step 1:** Review the whole branch with `/ponytail-audit`, as in M4. It reports only.
- [x] **Step 2:** Agree with the user which findings to fix. Each bug fixed gets a regression test and a `docs/devlog/bugs/` entry.
- [x] **Step 3:** `.\mvnw.cmd -B -T2 verify` and `bash scripts/saga-smoke.sh` pass again after the fixes.
