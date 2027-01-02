# Devlog Index

## Decisions
- [001: Flash-sale ticketing as the project](decisions/001-flash-sale-ticketing-as-project.md): picked for a provable "zero oversell" claim.
- [002: Redis claim + Kafka saga, MySQL baseline](decisions/002-redis-claim-kafka-saga-with-mysql-baseline.md): approach B, measured against approach A.
- [003: Add Redis](decisions/003-add-redis-to-stack.md): atomic Lua claim and TTL holds.
- [004: Java 25 + Spring Boot 4](decisions/004-java-25-spring-boot-4.md): latest LTS, virtual threads.
- [005: Spring Boot over Quarkus/Micronaut](decisions/005-spring-boot-over-alternatives.md): job demand and learning resources.
- [006: Maven with wrapper](decisions/006-maven-with-wrapper.md): simple conventions, reproducible builds.
- [007: Flyway for migrations](decisions/007-flyway-for-migrations.md): versioned plain-SQL schema over Liquibase / ddl-auto.
- [008: Testcontainers for integration tests](decisions/008-testcontainers-for-integration-tests.md): real MySQL locking over H2.
- [009: Quota row lock for per-user limit](decisions/009-quota-row-lock-for-per-user-limit.md): one lockable row per (user, event); fixes a race in the plan.
- [010: Reject reused idempotency keys](decisions/010-reject-reused-idempotency-keys.md): 422 when a key comes back with a different user/event/seat.
- [011: k6 in Docker for load tests](decisions/011-k6-in-docker-for-load-tests.md): open arrival-rate model, no build changes, grafana/k6 image.
- [012: MySQL-lock baseline](decisions/012-mysql-lock-baseline.md): row locks kept as the measured reference; 0 oversold, 53% 503s at ~1.36k req/s.
- [013: Compensate Redis hold on MySQL failure](decisions/013-compensate-redis-hold-on-mysql-failure.md): Redis claim first, release on MySQL error, TTL as backstop.
- [014: Spring Data Redis + Spring Kafka](decisions/014-spring-data-redis-and-spring-kafka.md): Boot starters over raw clients.
- [015: @Scheduled polling outbox relay](decisions/015-scheduled-polling-outbox-relay.md): SKIP LOCKED poller, at-least-once; Debezium is the upgrade.
- [016: Redis key per held seat](decisions/016-redis-key-per-seat-hold.md): native TTL per hold, per-user sorted set cleaned lazily.
- [017: Two Kafka listeners](decisions/017-two-kafka-listeners.md): `localhost:9092` for the host, `kafka:19092` for containers.
- [018: Free a hold only when the save never started](decisions/018-release-hold-only-when-save-never-started.md): when unsure, let the TTL free the seat; replaces part of 013.
- [019: Event type as a Kafka header](decisions/019-event-type-as-kafka-header.md): lets consumers tell events with identical fields apart.
- [020: Authorize, sell the seat, then capture](decisions/020-authorize-sell-seat-then-capture.md): a buyer who loses the seat is never charged, so no refunds.
- [021: HTTP to payment, Kafka to inventory](decisions/021-http-to-payment-kafka-to-inventory.md): the consumer only saves the order; a worker makes payment calls in parallel.
- [022: Shared outbox code](decisions/022-shared-outbox-code-in-common.md): one copy in `common`; each service keeps its own table.
- [023: Failed captures stay in the orders table](decisions/023-park-failed-captures-in-the-orders-table.md): replaces the dead-letter part of 020.
- [024: No processed-events table](decisions/024-no-processed-events-table.md): order state already ignores repeated and late messages.
- [025: Separate waiting-room service](decisions/025-separate-waiting-room-service.md): admitted buyers get a signed token that inventory checks locally.
- [026: Ticket counter for the waiting room](decisions/026-ticket-counter-for-the-waiting-room.md): take a number and compare it with "now serving"; replaces the planned sorted set.
- [027: HMAC admission token](decisions/027-hmac-admission-token.md): signed with the JDK, checked without a lookup; no JWT library.
- [028: Fixed-window rate limit](decisions/028-fixed-window-rate-limit.md): one expiring Redis counter; stops floods, not precise.
- [029: Sweep stranded holds](decisions/029-sweep-stranded-holds.md): a small job frees Redis holds that MySQL never recorded.
- [030: Waiting room for fairness](decisions/030-waiting-room-for-fairness.md): load tests showed no overload to prevent, so M5 proves fair entry instead.
- [031: Judge the queue, not the delay](decisions/031-judge-the-queue-not-the-delay.md): the fairness test checks the order strictly and only reports how late buyers notice.
- [032: Repair Redis from MySQL](decisions/032-rebuild-redis-from-mysql.md): after Redis loses data, the scheduled job restores seats, sales and live holds.
- [033: Prometheus and Grafana](decisions/033-prometheus-and-grafana.md): metrics from each service, collected every few seconds and drawn as charts.
- [034: Bash chaos script](decisions/034-bash-chaos-script.md): kills real containers with Docker Compose, without a new tool.

## Bugs
- [001: JAVA_HOME points to deleted JDK](bugs/001-java-home-points-to-deleted-jdk.md): Maven Wrapper couldn't find Java; fixed system variable.
- [002: mvnw not executable on Linux CI](bugs/002-mvnw-not-executable-on-linux-ci.md): Windows commit lost the executable bit; set with `git update-index --chmod=+x`.
- [003: Concurrency test ConnectException](bugs/003-concurrency-test-connect-exception.md): 1000 simultaneous connects overflowed the TCP accept queue; capped test in-flight requests.
- [004: Reused idempotency keys leaked results](bugs/004-shared-idempotency-keys-leaked-results-across-tests.md): global keys shared across tests; exposed a key-reuse API gap.
- [005: Load test passed when purchases broke](bugs/005-load-test-passed-when-purchases-broke.md): checks only guarded oversell; now require exactly 500 sold.
- [006: Replay response differed by microseconds](bugs/006-replay-response-differed-by-microseconds.md): Instant had µs, TIMESTAMP(3) has ms; truncate before saving.
- [007: Kafka ServiceConnection not found (Boot 4)](bugs/007-kafka-service-connection-not-found-boot4.md): bare spring-kafka lacks Boot 4's Kafka auto-config module; use the starter.
- [008: MySQL healthcheck passed during init](bugs/008-mysql-healthcheck-passed-during-init.md): ping used the socket, services use TCP; check 127.0.0.1 instead.
- [009: Lost commit reply double-held a seat](bugs/009-lost-commit-reply-double-held-a-seat.md): the undo step ran after MySQL had committed.
- [010: Slow Kafka blocked new holds](bugs/010-slow-kafka-blocked-new-holds.md): gap locks plus a 2s wait per row in the outbox relay.
- [011: Frozen Redis made buyers wait 60s](bugs/011-frozen-redis-made-buyers-wait-60s.md): no Redis timeout set; now 2s and a 503.
- [012: Colon in a user ID shared an order number](bugs/012-colon-in-user-id-shared-order-ref.md): joined fields were ambiguous; length prefix added.
- [013: Baseline 500 on long input](bugs/013-baseline-500-on-long-input.md): now 400, checked in the controller.
- [014: IDs ignored upper and lower case](bugs/014-ids-ignored-upper-and-lower-case.md): MySQL's default comparison; now binary.
- [015: Outbox backlog drained slowly](bugs/015-outbox-backlog-sent-100-per-second.md): one batch per second; now repeats while batches are full.
- [016: Declined order looked double-held](bugs/016-declined-order-looked-like-a-double-hold.md): the release updated Redis but not the MySQL hold row.
- [017: Second payment worker got no orders](bugs/017-second-payment-worker-got-no-orders.md): sorting before LIMIT locked every due order; now one status per query, on the index.
- [018: Slow payments blocked the outbox relay](bugs/018-slow-payments-blocked-the-outbox-relay.md): two scheduled jobs shared one thread; now two threads.
- [019: Payment worker paused with orders waiting](bugs/019-payment-worker-paused-with-orders-waiting.md): bug 015 repeated in new code; now repeats while batches are full.
- [020: Stuck carrier threads hung inventory](bugs/020-stuck-carrier-threads-hung-inventory.md): class loading blocked the few real threads behind virtual threads; now 16 of them.
- [021: Losing buyers waited for MySQL](bugs/021-losing-buyers-waited-for-mysql.md): Redis is asked first now, so a taken seat costs no database connection.
- [022: Seats stranded in Redis](bugs/022-seats-stranded-in-redis.md): held but never saved; a job frees them after about a minute.
- [023: Payment worker hid some errors](bugs/023-payment-worker-hid-some-errors.md): `submit` swallowed them; now `execute`.
- [024: Seat commands gave up too early](bugs/024-seat-commands-gave-up-too-early.md): retried for 5 minutes instead of 1.
- [025: A made-up event could skip the queue](bugs/025-fake-event-skipped-the-queue.md): two inputs gave the same Redis key; `}` is refused in event IDs.
- [026: Turns could be saved up](bugs/026-turns-could-be-saved-up.md): buyers who stayed away could all come in at once; tickets now end 5 minutes after their turn.

## Other
- [review-todo.md](review-todo.md): code the owner still has to review.
- [learnings.md](learnings.md)
- [sessions.md](sessions.md)
