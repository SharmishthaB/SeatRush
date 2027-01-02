# Learnings (append only)

- 2026-11-26: **Build tool**: downloads dependencies, compiles, runs tests, packages the app (Maven or Gradle).
- 2026-11-26: **Maven Wrapper (`mvnw`)**: a script in the repo that downloads a pinned Maven version, so every machine and CI build the same way.
- 2026-11-26: **Parent POM / multi-module**: a top-level `pom.xml` holds shared settings; each module (sub-project) inherits them. `spring-boot-starter-parent` pins compatible library versions for us.
- 2026-11-26: **TDD**: write a failing test first, then just enough code to pass. The first failure proves the test really checks something.
- 2026-11-26: **record**: an immutable data class in one line; Java generates constructor, accessors, `equals`, `hashCode`, `toString`.
- 2026-11-26: **sealed interface**: lists exactly which types may implement it, so a `switch` over it without a `default` must handle every type or it won't compile.
- 2026-11-26: **PATH vs JAVA_HOME** (gotcha): PATH finds the `java` command; build tools read `JAVA_HOME`. They can disagree. Open terminals keep old env values until restarted.
- 2026-11-26: **JUnit 5 / AssertJ** (test libraries from `spring-boot-starter-test`): JUnit runs `@Test` methods; AssertJ gives readable checks like `assertThat(x).isEqualTo(y)`.
- 2026-12-03: **CI (Continuous Integration)**: a server builds and tests every push automatically. GitHub Actions reads YAML workflows from `.github/workflows/`.
- 2026-12-03: **Git file mode** (gotcha): git stores an executable bit (`100755` vs `100644`). Windows can't set it, so use `git update-index --chmod=+x <file>` for shell scripts that Linux runs.
- 2026-12-03: **SELECT ... FOR UPDATE (pessimistic lock)**: reads a row and locks it until commit; other transactions wanting it wait. JPA: `@Lock(LockModeType.PESSIMISTIC_WRITE)`.
- 2026-12-03: **Isolation level**: what one transaction sees of others. MySQL default REPEATABLE READ adds gap locks on index ranges (deadlock-prone); READ COMMITTED doesn't, and is enough when you lock rows explicitly.
- 2026-12-03: **Deadlock prevention**: always take locks in the same order (here: quota row, then seat row), so two transactions can't wait on each other in a cycle.
- 2026-12-03: **Pass alone, fail in suite** (gotcha): almost always shared state between tests. Give each test its own data (here: unique eventId and keys).
- 2026-12-03: **Spring Boot 4 + Testcontainers 2.0**: `org.testcontainers.mysql.MySQLContainer` (new package), artifact `testcontainers-mysql`; JSON is Jackson 3 (`tools.jackson.*`).
- 2026-12-07: k6 `ramping-arrival-rate` can only start as many requests as it has free VUs. If latency is L seconds, max rate ≈ maxVUs / L. Check `dropped_iterations`: if it's non-zero, the target rate was not reached.
- 2026-12-07: k6 in Docker on Windows: join the compose network (`--network <project>_default`) and use the service name, not `localhost`; Git Bash needs `MSYS_NO_PATHCONV=1` and `$(pwd -W)` for the volume path.
- 2026-12-07: A Redis Lua script runs atomically (no other command runs in the middle), so "check seat free + check user limit + set hold" in one script can't race; no locks needed. Keys a script touches must be passed in `KEYS[]`, and sharing a `{hash tag}` keeps them on one Redis Cluster slot.
- 2026-12-07: Lazy expiry: the per-user sorted set is scored by hold expiry time, and the claim script deletes expired entries (`ZREMRANGEBYSCORE -inf now`) before counting, so no background cleanup job is needed for the 4-seat limit.
- 2026-12-07: **`save()` vs `persist()`** (gotcha): Spring Data's `save()` on an entity with a hand-set id calls `merge`, which silently UPDATEs an existing row. Use `EntityManager.persist` when a duplicate id must fail.
- 2026-12-07: **Time zones in tests** (gotcha): a `java.sql.Timestamp` passed to JDBC is shifted by the JVM's zone (IST here), while Hibernate stores `Instant` as UTC. Compute test times in SQL (`UTC_TIMESTAMP(3) - INTERVAL 1 HOUR`) instead.
- 2026-12-07: **Spying a Spring Data repository** (gotcha): repositories are interface proxies, so Mockito's `doCallRealMethod()` fails ("Cannot call abstract real method"). `@MockitoSpyBean` gives the spy a default answer that delegates to the real bean; reuse it: `doReturn(x).doAnswer(mockingDetails(spy).getMockCreationSettings().getDefaultAnswer())`.
- 2026-12-07: **`@MockitoSpyBean` and generics** (gotcha): Boot registers `KafkaTemplate<?, ?>`; a spy field typed `KafkaTemplate<String, String>` finds no bean ("Unable to select a bean to wrap"). Declare the field with the raw type.
- 2026-12-07: Kafka 3+ producers already default to `acks=all` and `enable.idempotence=true`, so no config is needed for them. `max.block.ms` (default 60s) is how long `send()` may block when the broker is unreachable; capped at 2s because the outbox relay holds a DB transaction while sending.
- 2026-12-24: **Advertised listener** (gotcha): a Kafka client uses the bootstrap address only once; the broker then tells it which address to use. In Docker, `localhost` there points each container at itself.
- 2026-12-24: **`localhost` vs `127.0.0.1` for MySQL tools** (gotcha): `localhost` uses the Unix socket, `127.0.0.1` forces TCP. A healthcheck should use the same path as the real clients.
- 2026-12-24: **Docker init scripts** (gotcha): files in `/docker-entrypoint-initdb.d` run only when the data volume is empty. Changing them later has no effect until `docker compose down -v`.
- 2026-12-24: **Offered vs completed load**: a ramp from 0 to 5,000/s over 60s offers about 150,000 requests, an average of 2,500/s. A service that keeps up will show about 2,500 req/s, so that number is the test's ceiling, not the service's.
- 2026-12-24: **Gap lock** (gotcha): at MySQL's default REPEATABLE READ, `SELECT ... FOR UPDATE` on a range also locks the empty space where new rows would go, so inserts wait. READ COMMITTED doesn't do this.
- 2026-12-24: **Unknown outcome**: a database error after "commit" was sent doesn't tell you whether it was saved. Only undo work when you know it wasn't.
- 2026-12-24: **Shared deadline**: a `.get(2s)` inside a loop can wait 2s per item. Compute one deadline before the loop and wait only for the time left.
- 2026-12-24: **Slow is different from down**: test a dependency that never answers (`docker pause`), not only one that fails at once.
- 2026-12-24: **Collation** (gotcha): MySQL's rule for comparing text. The default ignores case and accents; `utf8mb4_0900_bin` compares exactly.
- 2026-12-24: **Self-invocation** (gotcha): calling an `@Transactional` method from the same class skips Spring's proxy, so no transaction starts. Use `TransactionTemplate` or a separate bean.
- 2026-12-24: **Docker port binding**: `"6379:6379"` listens on every network address of the machine; `"127.0.0.1:6379:6379"` only on the machine itself.
- 2026-12-29: **Authorize vs capture**: authorizing a card reserves the money; capturing takes it. An authorization can be cancelled before capture, so nothing needs refunding.
- 2026-12-29: **Saga pivot**: the step after which a saga stops undoing and only retries forward. In M4 it is marking the seat SOLD.
- 2026-12-29: **Head-of-line blocking**: one slow message delays everything behind it in the same Kafka partition. Keep consumers fast and move slow calls to a worker.
- 2026-12-29: **`ConcurrentHashMap.compute`**: reads and changes one key as a single step, so two threads can't both act on the old value. `get` followed by `put` can. If the function throws, the old value stays.
- 2026-12-29: **Lost reply**: the server did the work, but the caller gave up before the answer arrived. The mock changes its state first and waits afterwards, so tests can produce this case.
- 2026-12-30: **Command vs event**: an event says what happened and can't be refused; a command asks for something and can be.
- 2026-12-30: **Dead-letter topic**: where a message goes when it can't be processed. Retry temporary failures first; send unreadable messages there at once, because retrying can't fix them.
- 2026-12-30: **`Propagation.MANDATORY`**: the method throws if the caller has no transaction. `Outbox.add` uses it, because an outbox row saved on its own guarantees nothing.
- 2026-12-30: **Missing JSON fields** (gotcha): Jackson fills a missing record field with null instead of failing. `FAIL_ON_MISSING_CREATOR_PROPERTIES` and `FAIL_ON_NULL_CREATOR_PROPERTIES` make it fail while reading.
- 2026-12-30: **Time zones** (gotcha): Hibernate stores an `Instant` as UTC, so comparing with MySQL's `NOW(3)` works here (the MySQL container's clock is UTC). This answers the open question from M3. But reading the same column with `JdbcTemplate` as an `Instant` uses this laptop's zone and was 5h30 off. Read times through Hibernate, or let MySQL compare them.
- 2026-12-30: **Final guard**: Redis decides quickly, but the sale only counts if `UPDATE seat ... WHERE sold_order_ref IS NULL` changes a row. MySQL locks that row during the update, so only one order can win.
- 2026-12-30: **Expiry on a shared key** (gotcha): `claim.lua` set a 5-minute expiry on the user's whole seat list with every hold. Once sold seats were on that list, a new hold would have made them expire too, and the 4-seat limit would have reset. Sold seats now have an infinite score, and a list containing one never expires.
- 2026-12-30: **Redis TTL -1** means the key never expires. Here that marks a sold seat, so `release.lua` refuses to free it.
- 2026-12-30: **Saga orchestrator**: one service stores the state of the whole purchase and decides the next step. The alternative, choreography, has no central state: each service reacts to the others' events.
- 2026-12-30: **Conditional update as a state machine**: `UPDATE ... SET status = <new> WHERE status = <old>` checks and moves in one step. 0 rows changed means the message was repeated or late.
- 2026-12-30: **`INSERT IGNORE`** (gotcha): it also hides other errors, such as text that is too long. `ON DUPLICATE KEY UPDATE order_ref = order_ref` ignores only duplicates.
- 2026-12-30: **Auto-created topics** (gotcha): by default Kafka creates a missing topic with 1 partition when someone sends to it. Both services declare the topics they share, so it doesn't matter which starts first.
- 2026-12-30: **Lease**: a claim that runs out by itself. The worker moves `next_attempt_at` 10s ahead, so nobody else takes the order. If the worker dies, nobody has to clean up.
- 2026-12-30: **Exponential backoff**: wait twice as long after each failure (1s, 2s, 4s ... up to 30s), so a struggling service gets room to recover.
- 2026-12-30: **Transactions belong to a thread** (gotcha): Spring ties a transaction to the current thread, so asking "is a transaction active?" inside a worker thread always says no. The test counts database connections in use instead.
- 2026-12-30: **End-to-end test**: runs the real services together. It checks what tests of single services can't: addresses, topic names, start order and message formats.
- 2026-12-30: **Git Bash changes paths** (gotcha): on Windows it rewrites arguments like `/opt/kafka/...` into Windows paths, which breaks `docker compose exec`. Put `MSYS_NO_PATHCONV=1` before the command.
- 2026-12-30: **SKIP LOCKED and sorting** (gotcha): InnoDB locks the rows it reads, not the rows it returns. If MySQL has to sort before `LIMIT` ("Using filesort" in `EXPLAIN`), one worker locks every matching row and the others get nothing.
- 2026-12-30: **FORCE INDEX**: tells MySQL to use the named index instead of choosing by estimated cost. Useful when correctness or locking depends on the index, not only speed.
- 2026-12-30: **Scheduled jobs share a thread** (gotcha): with virtual threads on, Spring runs all `fixedDelay` jobs on one thread, so a slow job delays the others.

## 2026-12-31: M5 load tests
- **Warm up before measuring.** A Java service is slow just after it starts, probably because the JVM (the program that runs Java) is still compiling the busiest code. The same 5,000-buyer test went from 30% errors to none within three runs, with no code change. A "before" measured cold and an "after" measured warm would have made the waiting room look good for the wrong reason.
- **Check the laptop's power first.** On battery, at about half CPU speed, the hold test returned thousands of 503s. On mains power, with other apps closed, it returned none.
- **Virtual threads can still deadlock on Java 25.** Virtual threads take turns on a few real "carrier" threads, by default one per CPU. A virtual thread that has to wait normally gives up its carrier. While it is loading a class it can't (this is called pinning). On 1 CPU, two pinned threads were enough to hang inventory-service. Known Java issue: JDK-8371045.

## 2026-12-31: M5 Task 2, token and rate limit
- **HMAC:** a hash that also needs a secret key. It proves who made the text and that nobody changed it. It doesn't hide the text, so a token must never contain secrets.
- **Check the signature before reading the content.** After that, the content is known to be ours, so parsing the expiry can't fail on hostile input.
- **Test a signature against another tool.** The expected token in `formatIsStable` was signed with `openssl`. A test that signs and checks with the same class would also pass if both were wrong in the same way.
- **A counter and its expiry belong in one script.** With two separate calls, a crash in between leaves a counter that never expires and blocks that user forever.

## 2026-12-31: M5 Task 3, waiting room
- **Work out progress from time instead of using a scheduled job.** Each request computes how far the queue has moved. No job can stop or run twice, and an unused queue costs nothing.
- **Cap what builds up while nobody uses it.** Without the cap, one quiet hour at 100 per second would let 360,000 buyers in at once.
- **Keep the remainder when rounding down.** 5ms at 300 per second is 1.5 turns. Dropping the half on every poll makes the queue slower the more people poll.
- **A test can pass for the wrong reason.** `frequentPollingLosesNoTurns` passed even with that bug, because the time the test itself took added turns that hid the lost ones. Breaking the code on purpose showed it; now the test counts its own time.

## 2026-12-31: M5 Task 4, holds need a token
- **Put the cheapest check first.** The token check needs no network call, so refusing a crowd without tokens costs almost nothing.
- **Prove an order by breaking the later step.** With Redis frozen, a missing token still gives 403. That is only possible if the token is checked before Redis.
- **403 or 429?** 403 means "you may not do this", so trying again won't help until you have queued. 429 means "you may, but not this often", so waiting is enough.

## 2026-12-31: M5 Task 5, measuring fairness
- **Measure the thing itself, not everything around it.** "Extra wait" includes polling, slow replies and a busy laptop. Asking "was anyone told to wait after their turn?" tests only the queue.
- **Don't move a limit because a test failed.** Find out what the number contains first. Then changing the check is a reasoned decision that can be explained.
- **A test that should fail must fail clearly.** With 1,000 buyers in 10s no queue built up, so a wrong rate showed only -203ms. With 1,000 in 2s it showed -7.9s.
- **Time-based turns keep running during an outage.** Nobody loses their place, but the people whose turn passed all come in together.
- **Splitting a check can hide a problem.** The new fairness check passed a cold-start run in which buyers got in a median of 7.5s late. It only asks if the queue's answers were right, so the delay must always be reported next to it.

## 2026-12-31: M5 final review
- **A load test only covers the behaviour you wrote into it.** All our buyers kept polling, so it could never show what happens when they stay away and come back together (bug 026).
- **Compare old and new under the same conditions.** Numbers from an earlier session are not a fair "before". Same start, same warm-ups, then compare.
- **Repeat before you claim.** Five runs suggested "at most 1,170 in 10s". Five more gave up to 1,417.
- **An example secret must not work.** If the placeholder is long enough to be accepted, someone will run with it.

## 2027-01-02: M6 Task 1, reconciler
- **The order of a repair can protect you.** A seat can't be claimed until it is in the seat list. Restoring that list last means nobody can take a sold seat while the repair is running.
- **Read the copy first, then the record.** The reconciler reads Redis before MySQL. The other way round, a hold made in between looks as if MySQL never saved it.
- **Look again at the moment you change something.** What the job read is already a little old, so `restore.lua` checks the seat once more in the same atomic step.
- **Not every difference should be repaired.** A seat sold in Redis but not in MySQL may be a sale that is halfway. The job counts it and leaves it alone.

## 2027-01-02: M6 Task 2, metrics
- **A gauge can be out of date without looking wrong.** It keeps its last value even if the job behind it has stopped. A count of finished runs shows whether to believe it.
- **Register a metric before it happens.** Otherwise "never happened" and "not measured" look the same, because both are missing from the page. Dead letters are the exception here: that counter appears with the first message.
- **Tests may not export metrics by default.** Spring Boot can switch that off in tests, so ours set `management.prometheus.metrics.export.enabled=true`, and the page works. Not tested without it.
- **Check the power cable before blaming the code.** The full test run took over 10 minutes on battery, with the CPU at 1500 of 2600 MHz.

## 2027-01-02: M6 Task 3, dashboard
- **A round trip costs more than the work.** Redis needed about 0.1s for 50,000 small commands, but sending them one at a time took about 8s. Sending up to 1,000 at once (pipelining) cut a whole run from about 10s to about 1s.
- **Inside a container, `localhost` is that container.** Prometheus reaches the services by their Compose names.
- **Hiding a login form is not turning off logins.** Grafana's API also accepts a name and password (basic auth), and the default is admin/admin. We turned both off and checked that it is refused.
- **Look at the data already there before measuring.** The database held 24,903 sold seats from old tests, so "10,000 sold seats" was really 34,903.

## 2027-01-02: M6 Task 4, chaos script
- **A crash is slower to recover from than a clean stop.** Kafka doesn't know that a killed consumer is gone. It waits for the session timeout before giving its messages to the next one.
- **A check that passes must also be able to fail.** With the reconciler slowed to once an hour, the Redis scenario failed. Otherwise "it recovered" could mean "we never broke it".
- **A repeated result can hide its own timing.** Redis recovered in 16-18s every time because the script always empties it at the same point between two reconciler runs, not because it always takes that long.
- **Recreating a container can leave its old volume behind.** `--renew-anon-volumes` gives the new container an empty one, but doesn't delete the old one.

## 2027-01-02: M6 branch review
- **Don't mix old data with a fresh look.** The reconciler trusted what it had read, then checked Redis again at the end. A wipe in between made the two disagree, and the repair did harm (bug 027).
- **Test your explanation before fixing.** A slow first call seemed to explain a failed timing test, but measuring showed it didn't (bug 028).
