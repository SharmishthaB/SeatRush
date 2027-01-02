# Interview Q&A (append only)

## Project choice and architecture (decisions 001-003)
- **Q: Ticketing is a classic interview question. Why should I find your version interesting?** A: Because it's measured, not just designed. I built a naive row-lock baseline and the final design, and compared them under load with an oversell count that must be zero. (Numbers: not measured yet.)
- **Q: If Redis says a seat is claimed, why do you still need a MySQL check?** A: Redis and MySQL are separate systems and can drift: a crash between the two writes, or Redis losing data on restart. A conditional `UPDATE ... WHERE status='HELD'` makes MySQL the source of truth, and a reconciler fixes drift.
- **Q: What breaks first at 10x traffic?** A: Planned answer: the waiting room's admission rate and the Kafka consumers. The waiting room throttles entry, and consumers scale by adding Kafka partitions. To be verified by load test.

## Stack (decisions 004-006)
- **Q: Why a sealed interface for events instead of a plain interface or an enum?** A: Each event carries different data (PaymentFailed has a reason), so an enum doesn't fit. Sealed means the compiler knows every type, so a switch that forgets a new event fails to compile instead of failing in production.
- **Q: What does the Maven Wrapper protect you from?** A: "Works on my machine" builds. It pins the Maven version in the repo, so CI and every developer use the same one.
- **Q: How do you keep database passwords out of Git?** A: Docker Compose reads them from a gitignored `.env` file; only `.env.example` with placeholders is committed. Compose refuses to start if a value is missing (`${VAR:?message}`).

## CI (Task 2)
- **Q: Your CI only runs unit tests on one module. How do you know it will catch real problems?** A: For now it proves the code compiles and the `common` tests pass on a clean Linux machine. From Task 3, `verify` also runs the integration tests against a real database, so CI covers the oversell tests too.
- **Q: Why `verify` and not just `test`?** A: `verify` runs every phase up to and including integration-test checks and packaging, so a broken jar or a failing integration test fails CI. `test` stops before those.
- **Q: What would you add to CI as the project grows?** A: A Docker image build per service, then caching and parallel module builds once build time becomes a problem (not measured yet).

## Baseline purchase service (Task 3)
- **Q: Every buyer of a hot seat waits on one row lock while holding a DB connection. What breaks at 10x?** A: The connection pool (20). Waiting transactions hold connections, so new requests can't get one; after Hikari's 2s `connection-timeout` they get 503 instead of hanging. That is the bottleneck the Redis design (Approach B) removes. Throughput: not measured yet (Task 4).
- **Q: Why not just a unique constraint or a conditional UPDATE instead of FOR UPDATE?** A: For the seat alone, `UPDATE seat SET status='SOLD' WHERE id=? AND status='AVAILABLE'` would work and is optimistic. But the per-user limit spans several rows, so I need a lock that serializes one user's purchases. The baseline is deliberately the classic pessimistic version to measure against.
- **Q: How do you know your concurrency test actually exercises contention?** A: 1000 buyers, 100 seats, released at once by a latch, about 10 buyers per seat, up to 200 requests in flight. It asserts zero oversold seats, sold ≤ 100, and successful responses = seats sold. It passed 3 runs in a row; that shows stability, not proof, so the oversell detector also runs in the load test.
- **Q: Your load test targeted 5,000 req/s but you report 1,357. Why the gap, and is the number honest?** A: With ~2s responses, 5,000 VUs can start at most ~2,500 requests/s, so k6 dropped about 65k iterations. 1,357 req/s is what actually completed. I report the achieved rate and keep the dropped count in `docs/metrics.md` next to it.
- **Q: How do you know the connection pool is the bottleneck?** A: I don't yet; it's "Suspected". Median latency sits at the 2s Hikari `connection-timeout` and 53% of responses are 503, which fits queueing for 20 connections. To prove it I'd export Hikari pending-threads metrics, or raise the pool and see whether 503s drop.
- **Q: Two runs gave 71% and 53% 503s. Is your benchmark reliable?** A: Only as a rough baseline. k6, the app and MySQL share one 4-CPU Docker VM, so they compete for CPU. For a real comparison I'd run several times on fixed hardware with the load generator on a separate machine, and report the spread.

## M3 Task 1: Redis Lua claim
- **Q: Why a Lua script instead of `WATCH`/`MULTI` or several Redis calls?** A: Separate calls let another client act between the check and the set. `WATCH`/`MULTI` (optimistic) would retry on conflict, which is wasteful when thousands of buyers fight over the same seat. A script runs as one atomic step with no retries.
- **Q: Redis is single-threaded. Is that the bottleneck at 10x?** A: Each claim is a few in-memory operations (microseconds), so one Redis handles far more than one MySQL row-lock path. Beyond that, events can be spread over a Redis Cluster; the `{eventId}` hash tag keeps one event's keys on one shard. Not measured yet.
- **Q: How did you check the script really prevents double holds?** A: An integration test with 1,000 parallel claims (10 buyers per seat, 100 seats) on real Redis gets exactly 100 holds. I also removed the "already taken" check on purpose, and 3 tests failed, so the tests catch the bug.

## M3 Task 2: hold API + transactional outbox
- **Q: Your service writes to Redis and then MySQL. What if the process dies between them?** A: The seat stays held in Redis with no MySQL row and no event. Nobody else can claim it, but nobody is oversold either; the 5-minute TTL frees it, and the M6 reconciler will report that drift. Compensation (release) only covers failures the process survives.
- **Q: Two copies of the same request arrive at once. Walk me through it.** A: Same user + key gives the same orderRef. The first wins the Redis claim; the second gets ALREADY_YOURS and never writes to MySQL. It returns the saved hold if it's committed, otherwise 409 IN_PROGRESS so the client retries. Writing on ALREADY_YOURS could recreate a hold the first copy already released.
- **Q: How do you test the compensation path without breaking a real database?** A: `@MockitoSpyBean` wraps the real `HoldStore` and makes `save` throw once; the test checks the Redis hold is gone. Removing the release call makes that test fail, so it's actually checking compensation.

## M3 Task 3: outbox relay to Kafka
- **Q: The relay sent a row, then crashed before marking it sent. What happens?** A: The transaction rolls back, `sent_at` stays NULL, and the next poll sends it again: at-least-once. The M4 consumers deduplicate on orderRef (a processed-events table), so a duplicate has no effect.
- **Q: Two inventory-service instances run the poller. Do they send the same row twice?** A: Not at the same time: `FOR UPDATE SKIP LOCKED` locks the rows one poller took and the other skips them. Duplicates can still come from the crash case above, which is why consumers deduplicate anyway.
- **Q: Row 1 fails to send and row 2 succeeds. Is ordering broken?** A: Yes, for that moment: row 2 is marked sent and row 1 goes out on the next poll. Kafka keeps order per partition (key = eventId), but the relay can reorder after a failure. M3 only emits SeatHeld, so order doesn't matter yet; if it does in M4, stop the batch at the first failure for that key.

## M3 Task 4: load test and packaging
- **Q: Your p99 dropped about 10x. Is that a fair comparison?** A: Partly. Script, load, machine and pool settings are the same, but the baseline completes a purchase while inventory only holds a seat. So I claim that seat contention no longer exhausts the service, not that purchases are 10x faster. I'll measure the full flow once payment exists.
- **Q: What is the maximum throughput of the Redis version?** A: Not measured. My ramp averages about 2,500 req/s and the service completed 95-97% of it, so I hit the test's ceiling. To find the limit I'd raise the rate step by step until latency or errors climb, with k6 on a separate machine.
- **Q: Losers still read MySQL. Why didn't the pool run out this time?** A: My explanation: that read is one short indexed lookup with no lock wait, so a connection is returned quickly. In the baseline, requests hold a connection while waiting for a row lock. I haven't confirmed it with Hikari metrics.
- **Q: How do you know Kafka got every event?** A: After the two runs, the outbox had 1,000 rows with 0 unsent, and the topic's offsets matched: 1,000 messages plus 1 from a manual test. That shows nothing was lost or duplicated in those runs. By design a crash can still cause duplicates, so consumers must deduplicate.

## M3 fixes from the audit (bugs 009-011)
- **Q: Your save to MySQL throws an exception. Do you free the seat in Redis?** A: Only if I know nothing was saved, for example when no transaction could start. If the connection died during commit, MySQL may have saved the hold, so I leave the seat blocked and the 5-minute TTL frees it.
- **Q: Does a Kafka outage affect buyers?** A: It did at first: the relay's locking read blocked outbox inserts, so holds waited about 14.6s with Kafka frozen. Now the relay uses READ COMMITTED and one 2-second deadline per batch. In the same experiment, holds took under 0.1s and all events went out once Kafka returned.
- **Q: How did you test a dependency that hangs instead of failing?** A: For Redis, the test pauses the real container. For Kafka, `send` returns a future that never completes. I also paused both on the running stack and timed real requests.

## M3 audit fixes, part 2 (bugs 012-015, decision 019)
- **Q: Why a new Flyway migration instead of editing V1?** A: Flyway stores a checksum of every migration it has run. Editing V1 would fail validation on any database that already ran it, so changes always go in a new version.
- **Q: Your relay now loops. Can it loop forever?** A: It continues only while every row of a full batch was sent, so any failure ends it. It could run for a long time if new rows arrived faster than it sends them, but each batch is a separate transaction, so its locks are still released.
- **Q: Why did you delete a test?** A: It tested a function that existed only in the test file, so no change to real behaviour could make it fail. M4's real `switch` over the sealed interface gives the same compile-time check.

## M4 design: payment order (decision 020, not built yet)
- **Q: The seat is sold but the capture fails. Now what?** A: The seat stays sold and I retry the capture with the same idempotency key. If it keeps failing, it goes to the dead-letter topic for a person to handle. The risk is an unpaid sold seat, which I prefer to a charged buyer with no seat.
- **Q: The authorize call times out. Did it work?** A: Unknown, so I retry with the same idempotency key, which can't authorize twice. If the hold expires first, I cancel the payment, and the cancel also blocks an authorization that arrives later.
- **Q: Why not just charge and refund?** A: It's one step fewer, but it takes money from people who lost the seat, and refunds are slow and can fail. The cost of my choice is an extra state and no support for payment methods that can't authorize separately.

## M4 design: service communication (decision 021, not built yet)
- **Q: Why not add partitions instead of a worker?** A: The key is eventId, so one concert always uses one partition however many there are. Keying by order would spread the load, but then messages about the same seat could arrive out of order.
- **Q: inventory-service is down when an order needs its seat sold. What happens?** A: The command waits in Kafka and the order stays in CONFIRMING. When inventory is back, it checks whether the order still holds the seat. If not, it rejects, and booking cancels the authorization.
- **Q: What if payment-service is down instead?** A: The worker retries with a growing delay until the hold deadline. After that it stops trying to authorize and cancels the payment, so the buyer isn't charged.

## M4 design: corrections (decisions 022-024, not built yet)
- **Q: Earlier you planned a processed-events table. Why did you drop it?** A: Each message is tied to one order and one expected state, so a conditional update already ignores repeats and late messages. A consumer without its own state, such as an email sender, would still need the table.
- **Q: Where does a failed capture go?** A: To the order state CAPTURE_FAILED, not the dead-letter topic as I first wrote. Capture is an HTTP call, so there is no message to move.

## M4 Task 1: mock payment-service
- **Q: Two copies of the same authorize call arrive together. Can one be approved and the other declined?** A: No. The decision happens inside `ConcurrentHashMap.compute`, which is atomic per key, so the second call sees the stored result. A test sends 100 parallel copies for each of 50 orders and expects one answer per order. This works for one instance only; with several I'd use a database row.
- **Q: Why can you cancel a payment that doesn't exist?** A: If an authorize call timed out, I don't know whether it arrived. Storing CANCELLED means a late authorize is refused instead of reserving money for a buyer who has already lost the seat.
- **Q: What does your mock not show?** A: Real gateways have amounts, webhooks, expiring authorizations and more failure types. Mine also forgets everything on restart. It covers the cases my saga must handle: slow replies, declines and repeated calls.

## M4 Task 2: shared messages, outbox and error handling
- **Q: Your consumer retries for a minute. Doesn't that block other messages?** A: Yes, everything behind it in the same partition waits. I accept that because it keeps one concert's messages in order, and the usual cause, a database outage, would fail the next message too. Unreadable messages skip the retries, so they don't block anything.
- **Q: What does a shared library cost you in microservices?** A: Both services must agree on the outbox code, so a breaking change affects both. They're built from one repository, so tests catch that together. The data stays separate: each service has its own outbox table.
- **Q: How do you know moving the outbox didn't break it?** A: I moved the classes without changing their logic, and the existing relay tests, including the regression tests for a slow Kafka and a large backlog, still pass against the moved code.

## M4 Task 3: selling a seat
- **Q: Redis already guarantees one holder. Why check again in MySQL?** A: Redis can lose its data. The seat would then look free, and a second buyer could hold and pay for it. The conditional update in MySQL refuses the second sale, and that buyer's authorization is cancelled.
- **Q: What if the service dies after Redis is updated but before MySQL?** A: Kafka hasn't had the command confirmed, so it delivers it again. Redis says yes again for the same order, and MySQL then saves the sale. Until then the seat is blocked, which is the safe side.
- **Q: Why ask MySQL first whether the seat is already sold to this order?** A: A duplicate command after Redis lost its data would find no hold and send SeatRejected, which could cancel the payment for a completed sale. I removed the check on purpose, and the test for this case failed.

## M4 Task 4: booking-service orders and replies
- **Q: Why does one service orchestrate instead of each reacting to events?** A: The whole purchase is visible in one table, so I can see where an order is stuck and handle deadlines in one place. The cost is that booking-service knows about payment and inventory. With only a notification service to add, that one can simply listen.
- **Q: How did you test the dead-letter topic?** A: With a real Kafka. I send broken JSON, an old message with a missing field and a message of the wrong kind, then a good one for the same concert. The first three land in the dead-letter topic and the good one still creates its order. Other tests cover a failure that recovers and one that doesn't.
- **Q: A buyer asks for their order right after holding a seat and gets 404. Is that a bug?** A: It's eventual consistency. The order exists once `SeatHeld` has travelled through the outbox and Kafka, usually after about a second (the outbox polls every second; I haven't measured the full delay). The client should retry.

## M4 Task 5: payment worker
- **Q: Two workers call authorize for the same order. Is the buyer charged twice?** A: No. The lease makes it unlikely, because it lasts 10s and a call takes at most about 4s. If it still happens, payment-service returns the stored result for that order number, and only one worker's conditional update moves the order.
- **Q: The hold runs out while you wait for an authorization. What happens?** A: If the answer is yes, I still ask inventory to sell the seat, and it refuses because the hold is gone, so I cancel. If there was no answer, the next try sees the deadline has passed and cancels instead of authorizing again.
- **Q: Capture gives up after 10 tries, but cancel never does. Why?** A: A failed capture means someone has a seat they haven't paid for, so a person should look at it. A failed cancel only means reserved money hasn't been freed yet, and repeating it is harmless.

## M4 Task 6: the whole saga
- **Q: You kill booking-service in the middle of an order. What is lost?** A: Nothing. The order's state is in MySQL and unread messages wait in Kafka. I tested two moments: before the order was saved, and while it waited for inventory. Both orders finished after a restart. I tested each once by hand; automated chaos tests are planned for M6.
- **Q: How do you know money and seats agree?** A: I ran 100 orders with about 30% declines, then compared the two databases: 71 confirmed orders, 71 sold seats, and no order whose status disagreed with the seat's owner.
- **Q: How would you scale the saga?** A: Orders are claimed with SKIP LOCKED, so I can add booking-service instances. The limit is one partition per concert, so one very large sale is handled by one consumer. That consumer only does short database writes. I haven't measured its maximum.

## M4 audit fixes
- **Q: payment-service is down and every batch is full. Does `runAll` loop forever?** A: No. A failed order gets a later retry time, so it isn't due again at once. The loop ends when fewer than 50 orders are due, and the failed ones come back after their wait.
- **Q: You always take CAPTURING orders first. Can the others starve?** A: Not for long. An order only reaches CAPTURING after being authorized, so captures can't keep growing without authorizations. Failed captures wait longer each time and stop after 10 tries.
- **Q: What does FORCE INDEX cost you?** A: The query is tied to the index name, so dropping or renaming that index breaks it. I accept that because the locking depends on the index, and a test covers it.

## M5 design: waiting room (built in Tasks 2-4)
- **Q: inventory-service handled 10,000 attempts per second at peak without a 503. Why add a queue?** A: That was with up to 4 CPUs. Limited to 1 CPU and freshly started, it answered 49% of requests with 503 at a peak of 5,000. Once warm, the same 1 CPU coped with 5,000 buyers who each tried once. So a queue only helps when demand stays above what the service can do, and I have to show such a load. I still have to measure that the queue works.
- **Q: Isn't the queue just moving the overload to another service?** A: It moves the crowd to cheaper work. Checking your place is one small Redis script, while a hold request also reads MySQL. Whether that is enough is for the load test to show.

## Bug 020: the hang
- **Q: Didn't Java 24 fix virtual thread pinning?** A: Only for `synchronized` blocks. A virtual thread still can't leave its carrier while native code is on its stack, and class loading is such a case.
- **Q: Why 16 carriers and not 2 or 1,000?** A: It is a judgement, not a tuned number. It leaves room for several stuck threads, and idle carriers cost little. The operating system still shares the CPU between them.

## Audit fixes (bugs 021-024)
- **Q: You check Redis, then MySQL, then Redis again. Isn't the first check a race?** A: It is only a shortcut for saying no. If the seat is taken a moment later, the claim script still decides. A wrong "free" costs one extra lookup and can't cause a double hold.
- **Q: What if the sweeper frees a seat whose save is just slow?** A: It waits 60 seconds, so that is very unlikely. If it happens, two people hold the seat, but the sale checks Redis and MySQL for the order, so one is rejected and never charged.

## M5 goal change (decision 030)
- **Q: Your service copes without a queue. Why build one?** A: Coping is not the same as being fair. Without a queue, seats go to whoever sends requests fastest, so scripts win. With one, your place depends on when you arrived.
- **Q: How do you prove a queue is fair?** A: If I join at place 812 and 100 people enter per second, my turn comes after 8.12 seconds. For every buyer I compare that with the real wait. Nobody may be early, and nobody more than 3 seconds late. That is the plan; it hasn't been measured yet.

## M5 Task 2: token and rate limit
- **Q: A buyer copies their token to a friend. What happens?** A: It only works with the buyer's own user ID and event. There is no login, so the friend could also send that user ID, but both would share one 4-seat limit and one request limit.
- **Q: How would you change the secret without breaking the sale?** A: Not supported yet: tokens signed with the old secret would stop working. The usual way is to accept the old and new secrets for 5 minutes, the longest a token lives, and sign only with the new one.
- **Q: What if Redis is down when the limiter runs?** A: The check fails, so the request is refused rather than let through. That costs nothing extra, because holds and the queue need Redis anyway.

## M5 Task 3: waiting room service
- **Q: Why not a Redis list or sorted set of waiting buyers?** A: Finding your place in a list means searching it. With a counter, your place is one subtraction, however long the queue is (decision 026).
- **Q: What if a buyer closes the tab?** A: Their turn passes unused, so fewer than 100 per second may really enter. I accept that: letting in too few is safe, and guessing who left could let in too many.
- **Q: What if you run two copies of this service?** A: It should work, because all state is in Redis, each step is one script, and the time comes from Redis's clock. I have only run one copy.

## M5 Task 4: holds need a token
- **Q: What if the waiting room is down during the sale?** A: Nobody new gets in, but buyers who already have a token can still hold seats, because inventory checks tokens itself.
- **Q: Both services share one secret. What is the risk?** A: If either leaks it, anyone can make tokens. With a key pair, inventory would hold only a public key that can check but not sign. For two services I run myself, one secret is simpler (decision 027).
- **Q: Can a bot with a valid token hold every seat?** A: No. A token fits one user and event, with 4 seats at most and 10 requests per 10 seconds. A bot with many user IDs gets many places, though. Only a login would fix that.

## M5 Task 5: measuring fairness
- **Q: How do you know the queue is fair?** A: For each of about 5,000 buyers I compare the real wait with place divided by rate. In ten measured runs nobody was more than 2ms early. In the eight runs that checked it, nobody was told to wait after their turn.
- **Q: Did every test pass?** A: No. I first said nobody may be over 3 seconds late, and that failed. The number included polling and slow replies, so I now check the queue's answers strictly and report the delay separately. A slow service can still pass, so I always give both numbers.
- **Q: What happens if the waiting room is down for 10 seconds?** A: Places are safe in Redis, but turns keep passing. In my test about 2,400 people then came in within 10 seconds instead of 1,000. A cap would smooth that, but everyone behind them would wait longer.

## M5 final review (bug 026)
- **Q: Does your waiting room really let in only 100 buyers per second?** A: Turns pass at exactly that rate, but buyers notice them unevenly, so the busiest 10 seconds had up to 1,417 entries instead of 1,000. People can also be up to 5 minutes late for their turn. It controls the average, not every second.
- **Q: A change made your numbers worse. What did you do?** A: I measured the old version the same way before blaming the change. It was no better, so my first runs had simply been calmer. I corrected the claim instead of keeping the better number.

## M6 Task 1: reconciler
- **Q: Redis comes back empty in the middle of a sale. What do buyers see?** A: "Not found" for every seat, because the seat list is gone too. The next run, at most about 30 seconds later, restores sales, then live holds, then the list. Orders confirmed in that gap are rejected and their payments cancelled.
- **Q: Why not just turn on Redis persistence?** A: It would make losing data rarer, and I could add it. But a log on disk can be lost as well, and it can't fix other differences between the two stores. Rebuilding from MySQL covers both.
- **Q: What if two copies of the job run at once?** A: Nothing breaks. Each repair is one atomic script that first checks if the seat is already right, so the second copy finds nothing to do. It only wastes work.

## M6 Task 2: metrics
- **Q: Your dashboard says "0 drift". How do you know it is true?** A: I also publish how many reconciler runs have finished. If that number stops rising, the 0 is old. A failed run doesn't count.
- **Q: Why count orders in MySQL instead of adding one in the code when an order moves?** A: A number kept in memory is lost on restart and wrong with two copies of the service. The count in MySQL is always right, and an index covers it. It costs five small queries each time Prometheus asks, and it is missing while MySQL is down.
- **Q: Why not open every Actuator page?** A: Some show settings or a copy of memory, which can contain passwords. I open two and test that two dangerous ones give 404.

## M6 Task 3: dashboard
- **Q: Your repair job was slow. How did you find out why?** A: I compared two clocks. The run spent about 8s reading Redis, but Redis's own counters showed about 0.1s of work. So the time went into waiting for 50,000 separate answers, not into slow commands. Sending them in batches cut a run from about 10s to about 1s.
- **Q: Why does Prometheus fetch the numbers instead of the services sending them?** A: The services don't need to know that Prometheus exists, and a failed fetch is itself a sign that a service is down. The cost is up to 5 seconds of delay, and anything between two fetches is missed.
- **Q: Is your p99 exact?** A: No. Prometheus counts requests in time ranges and estimates within one of them. For exact numbers I use the k6 results.

## M6 Task 4: chaos script
- **Q: booking-service was running after 12 seconds. Why did orders take 47?** A: I killed it, so it never left the Kafka consumer group. Kafka waits for the session timeout, 45 seconds by default, before it gives the messages to the new process. I could shorten that, but then a short pause could look like a crash.
- **Q: How do you know the orders weren't already finished when you killed it?** A: The script counts them in MySQL right after the kill, and fails if all 50 are confirmed. In my runs none were.
- **Q: What does your chaos test not cover?** A: Slow or broken networks, MySQL or Kafka going down, and two failures at once. It is also one laptop with 50 orders, so it shows correctness, not speed under load.

## M6 Task 5: final benchmark
- **Q: Your p99 fell from about 300-480ms to 50ms. What did you change?** A: The likeliest reason is that Redis now refuses buyers of a taken seat before any MySQL lookup. But I didn't test that change alone, and the laptop may have been quieter, so I call it suspected.
- **Q: How many requests can it handle?** A: I don't know. It completed 99.8% of about 2,500 per second, so the test was the limit, not the service. Finding the maximum needs a stronger load generator on a separate machine.
