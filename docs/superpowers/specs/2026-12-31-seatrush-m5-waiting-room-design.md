# M5 design: waiting room, admission token, rate limits

- Date: 2026-12-31
- Status: First version approved on 2026-12-31 (decisions 025-028). Goal changed to fairness the same day (decision 030); this version was approved the same day
- Builds on `2026-11-24-seatrush-design.md`. Where they differ, this document wins for M5.

## Intent
Let buyers into the sale in the order they arrived, at a set rate. Without a queue, seats go to whoever sends requests fastest. The owner must be able to explain every line in an interview.

**Goals**
- Nobody can hold a seat without being admitted.
- A buyer's wait depends only on their place, not on how often they refresh.
- Entry never exceeds the set rate.
- All of this is measured with thousands of buyers, not only unit-tested.

**Non-goals:** claiming that the queue prevents overload, login, CAPTCHA, a web page, telling waiting buyers the concert is sold out, changing the admission rate automatically, a waiting room for the baseline, more than one Redis.

**Failure even if it works:** a doc claims overload protection, or anything else that wasn't measured.

## Why not overload protection
That was the first goal. Load tests on 2026-12-31 led to five fixes (bugs 020-024). After them, a warm inventory-service on 1 CPU handled 5,000 retrying buyers with no 503s. See `docs/metrics.md` and decision 030. The queue still caps how many buyers are active, but we don't claim a benefit from that.

## Terms
- **Admission token:** a short-lived pass saying "this user may hold seats for this event".
- **HMAC:** a signature made with a secret key. Only services that know the secret can make or check it.
- **Rate limit:** the most requests one user or IP address may send in a period.
- **Fixed window:** count requests for 10 seconds from the first one, then start again at zero.

## Approaches
- **Place** (decision 025): gateway in front / inside inventory-service / **separate service (chosen)**.
- **Queue** (decision 026): Redis sorted set / **ticket counter (chosen)**.
- **Token** (decision 027): random token stored in Redis / JWT library / **small HMAC token using only the JDK (chosen)**.
- **Rate limit** (decision 028): token bucket / Bucket4j library / **fixed window in Redis (chosen)**.

## Flow
```mermaid
sequenceDiagram
    participant C as Buyer
    participant W as waiting-room-service
    participant R as Redis
    participant I as inventory-service
    C->>W: join
    W->>R: next ticket number (or the one you have)
    W-->>C: WAITING, place 812, ask again in 2s
    loop every 2s
        C->>W: status
        W->>R: move "now serving" forward, compare
    end
    W-->>C: ADMITTED + token
    C->>I: hold + X-Admission-Token
    Note over I: check signature, user, event, expiry<br/>before Redis or MySQL
    I-->>C: 200 held / 403 without a valid token
```

## Parts

### waiting-room-service (new, port 8084, Redis only)
- `POST /api/queue/events/{eventId}/join` and `GET /api/queue/events/{eventId}/status`, both with `X-User-Id`.
- Answer: `WAITING` with `position` and `retryAfterSeconds`, or `ADMITTED` with `token` and `expiresAt`.
- Joining twice returns the same place. Status without a ticket is 404. Bad input is 400, over the limit 429, Redis down 503.

**Redis keys**

| Key | Holds | Expires |
|---|---|---|
| `queue:{eventId}` | last number issued, now serving, last update time | 24h after last use |
| `ticket:{eventId}:{userId}` | this user's number | 5 minutes after the turn is due (first version: 1h after the last poll; bug 026) |

**One Lua script does each step**, so two requests can't clash. It uses Redis's own clock, so several instances agree on the time.
1. Work out how many turns have passed since the last update (`time × rate`) and move "now serving" forward. Leftover fractions of a turn are kept.
2. "Now serving" never passes the last number issued. A quiet hour must not save up turns and let a whole crowd in at once.
3. A buyer is admitted when their number is at or below "now serving".

The token expires with the admitted ticket. Asking again returns a token with the same expiry, so nobody can extend it. After that, the buyer joins again at the back.

### Admission token
- Format: `base64url(eventId).base64url(userId).expiry.signature`. The signature is HMAC-SHA256 over the first three parts. Encoding each part keeps the dots unambiguous (same lesson as bug 012).
- The secret comes from `ADMISSION_SECRET`. A service won't start if it is missing or shorter than 32 bytes.
- Signatures are compared in constant time (`MessageDigest.isEqual`), so response times don't help someone guess one.
- It can be reused until it expires, because a buyer may need several tries and can hold up to 4 seats.

### inventory-service (changes)
- The hold endpoint needs `X-Admission-Token`. Missing, forged, expired, or for another user or event: 403 `ADMISSION_REQUIRED`, before any Redis or MySQL call.
- After that, the per-user limit: 429 `RATE_LIMITED`.
- Seeding, stats and Kafka messages don't change.

### Rate limits
| Where | Counted per | Default |
|---|---|---|
| waiting-room-service, both endpoints | IP address | 500 per 10s |
| inventory-service, hold | user and event in the token | 10 per 10s |

- The waiting room counts by IP, because user IDs can be made up. Inventory counts by user, because the token has fixed who that is.
- The IP is the one that opened the connection. `X-Forwarded-For` is ignored, because anyone can fake it.
- A fixed window can let through up to twice the limit around the change of window. That is acceptable for stopping floods.

### `admission` (new small module)
Holds the token and rate-limit code that both services share. It can't go in `common`, because `common` brings in JPA and Kafka, and the waiting room uses neither.

## Load test
5,000 buyers arrive over 10 seconds, join, poll every 2s, and try to hold a seat once admitted. No CPU limits. At 100 buyers per second this takes about a minute.

**How we measure fairness.** When you join at place 812 and 100 buyers enter per second, your turn comes after 8.12s. So for every buyer:

`extra wait = real wait - place / rate`

| Claim | Measured as | Must be |
|---|---|---|
| Nobody gets in early | smallest extra wait | above -0.1s |
| Nobody is forgotten | "wait" answers given after the buyer's turn (decision 031; first version: largest extra wait under 3s, which failed) | none, with 100ms of tolerance |
| Refreshing doesn't help | the same two limits, for 2% of buyers (100) who rejoin every 0.2s | the same limits |
| Entry stays at the set rate | most admissions seen in any 10s | at most 12s' worth of turns (buyers notice their turn up to 2s late) |
| Nobody skips the queue | holds without a token or with a forged one, 200 per second | all 403, 0 seats |

- **One honest exception:** someone who asks more often notices their turn up to 2s sooner. Their place doesn't change.
- Also reported: queue wait (p50, p99), poll time (p99) and hold time (p99).
- Two runs on mains power, after a warm-up. The IP limit is raised for tests, because all k6 traffic comes from one address.
- **Restart check, by hand:** restart waiting-room-service during a run. Places are in Redis, so the limits for "early" must still hold; waits may be longer.

The admission rate is 100 buyers per second. It is a choice, not a tuned number: at most 10 tries each means about 1,000 holds per second, and a warm inventory-service on 1 CPU handled about 2,000.

## What can go wrong
| Case | Result |
|---|---|
| Buyer refreshes or joins twice | Same place; may notice their turn up to 2s sooner |
| Buyer closes the page | Their turn is wasted; entry is slower |
| Bot invents many users | Only the IP limit slows it; many IPs get past it |
| Many real buyers share one IP (a campus) | They share one limit, so some may get 429 |
| Redis loses its data | Places are lost and buyers join again; tokens already given still work |
| Waiting room is down | No new buyers; admitted ones can still hold |
| Secret leaks | Anyone can make tokens until it is changed on both services |
| Admitted buyer's token expires before a retry | 403; they must queue again |
| Someone joins made-up events | Unused keys sit in Redis until they expire |

The waiting room and inventory share one Redis, so a queue flood could slow holds. Separate Redis servers would fix it.

## Tests
- **Queue (real Redis):** arrival order; same place on rejoin; 1,000 parallel joins get 1,000 different numbers; admits at the set rate; a quiet period saves up no turns; expiry is not extended by polling.
- **Token:** valid; changed user, event, expiry or signature; wrong secret; expired; broken text; short secret stops startup.
- **Limits:** the request over the limit gets 429; the next window allows it; users don't affect each other.
- **Inventory:** each bad token gets 403 and creates no hold; existing hold tests send a valid token.
- **Whole stack (Compose and CI):** `saga-smoke.sh` joins, gets admitted, then holds; a hold without a token gets 403.

## Setup changes
- Compose gains waiting-room-service. `.env.example` gains `ADMISSION_SECRET`, so an existing `.env` needs it too.
- No new outside libraries and no database changes.

## Left to the builder
Class names, exact response wording, and task order.
