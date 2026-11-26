# Design: "SeatRush" — Flash-Sale Ticketing Backend

## Context / why
User (student, targeting **Backend / SDE** roles) wants one resume project that stands out, is not a CRUD clone, and that they can defend deeply in interviews. Skills to showcase: Java, Spring Boot, REST, microservices, MySQL, Docker, Kafka, Linux, Git, GitHub Actions (AI skills optional/secondary). Web research (2026) says standout backend projects = focused domain + real async event flows + failure handling + **measured load-test numbers** + documented trade-offs.

Core claim the project must prove: **"N thousand concurrent buyers, 500 seats, zero double-sells, X req/s — measured."**

## Goals
- Guarantee no seat is ever sold twice under heavy concurrency.
- Survive traffic spikes (virtual waiting room + async pipeline).
- Show failure handling: payment timeout, service crash, Redis/DB drift.
- Before/after benchmark: MySQL-lock baseline vs final design.
- Every major choice recorded as an ADR the user can defend.

## Non-goals
- Real payment gateway (mocked payment service with configurable latency/failure rate).
- Polished frontend (minimal page or just API + load-test scripts).
- Kubernetes / cloud deploy (docker-compose is enough; K8s optional later).

## Anti-goals (failure even if it "works")
- Tech-stack bingo: any component the user can't justify in an interview.
- Claims without numbers.
- Too many services for the user to explain end to end.

## Approaches considered
- **A. MySQL row locks** (`SELECT … FOR UPDATE`): simple and correct, but the DB becomes the bottleneck. → Kept as the **measured baseline**.
- **B. Waiting room → Redis Lua claim → Kafka saga → MySQL guard** — **CHOSEN**. Industry-standard; richest interview surface.
- **C. Kafka single-writer per event**: lock-free and fair, but async UX is harder to explain. Rejected; mentioned in the ADR as an alternative.

## Architecture (chosen)
Services (Spring Boot 4, Java 25), all in one Git monorepo:
1. **gateway/waiting-room** — issues queue tokens, admits users at a configurable rate (Redis sorted set), rate limits per IP/user.
2. **inventory-service** — Redis Lua script: atomically checks seat free + per-user limit, then sets a HELD hold with a 5-min TTL. Returns an order reference. Publishes `SeatHeld` via the **transactional outbox** (MySQL outbox table → poller/Debezium-lite → Kafka).
3. **booking-service** — consumes `SeatHeld`, creates order (idempotent on orderRef), drives the **saga**: requests payment → on `PaymentSucceeded`, MySQL conditional update `UPDATE seat SET status='SOLD' WHERE id=? AND status='HELD' AND hold_ref=?` (final guard) → emits `BookingConfirmed`. On failure/timeout, emits `SeatReleased` (compensation).
4. **payment-service (mock)** — configurable latency/failure; idempotency keys.
5. **notification-service** — consumes `BookingConfirmed`, logs/sends email stub.
6. **reconciler** (scheduled job in inventory-service) — compares Redis vs MySQL and fixes drift; expired holds are treated as free lazily (correctness never depends on the sweeper).

Kafka topics are partitioned by `eventId`; each has a dead-letter topic with retry/backoff. Consumers are idempotent (processed-event table).

Data: MySQL (events, seats, orders, outbox, processed_events); Redis (inventory bitmap/hash, holds, waiting-room queue). Redis is **new to the stack**; this is my call, justified by the research.

## Proof & polish
- **k6 load tests**: baseline A vs B; report throughput, p99 latency, and oversell count (must be 0). Results in the README with charts.
- **Chaos scenarios**: kill booking-service mid-saga, payment failure rate 30%, Redis restart → show recovery.
- **Observability**: Micrometer + Prometheus + Grafana dashboard (my call; strong demo value).
- **CI**: GitHub Actions — build, unit tests, Testcontainers integration tests (MySQL/Kafka/Redis), Docker image build.
- **docker-compose up** runs everything locally.
- **docs/devlog/decisions/**: one ADR per decision (Redis vs DB locks, outbox, saga choreography vs orchestration, lazy expiry, why Kafka).

## Optional stretch (AI, only after the core is done)
A small "ops assistant" (RAG over ADRs + Grafana metrics) — explicitly optional so it doesn't dilute the backend story.

## Web verification (2026-11-24) — changes made
- Ticketing is a common interview *question*, so a plain booking app looks generic; depth (load-test numbers, failure cases, trade-offs) is the differentiator → confirms the proof-and-chaos focus.
- **Saga style → hybrid**: booking-service *orchestrates* the core saga (hold → pay → confirm/compensate; easier to debug and explain, saga state is visible in a table); notification/analytics are *choreographed* subscribers.
- **Outbox relay → polling publisher** (simple, ~1s latency); Debezium CDC is documented in an ADR as the production upgrade, including its "silent stall" failure mode.
- Outbox is at-least-once → idempotency keys on **all** write APIs and consumers.
- Waiting room adds bot defenses: per-IP/user rate limit plus a one-token-per-user rule.
- Sources: hellointerview flash-sale/ticketing, techinterview.org ticketing & saga/outbox posts, nitinkc saga+outbox deep dive, aloknecessary orchestration-vs-choreography.

## Builder's calls (user can override)
Project name "SeatRush"; **Java 25 LTS + Spring Boot 4.x (latest stable)** — modern syntax (records, pattern matching, sealed event types, `var`), virtual threads enabled (`spring.threads.virtual.enabled=true`) with an ADR + benchmark on their effect; Boot 3.x is past OSS support; non-LTS Java 26 avoided; Redis added; saga orchestrated by booking-service (hybrid); outbox via polling publisher; k6 for load tests; Grafana; hold TTL 5 min; per-user limit 4 seats.

## Build order (milestones)
1. Monorepo + docker-compose (MySQL, Redis, Kafka) + CI skeleton.
2. Baseline A (single service, MySQL locks) + k6 test → baseline numbers.
3. Inventory service with Redis Lua claim + outbox.
4. Booking saga + mock payment + compensation + DLQ.
5. Waiting room + rate limiter.
6. Reconciler, chaos tests, Grafana, final benchmark, README + ADRs.

## Verification
- Integration tests (Testcontainers) assert zero oversells with 1,000 parallel claims on 100 seats.
- k6 run: 0 oversells, record req/s and p99 for A vs B.
- Chaos scripts: every scenario ends with Redis and MySQL consistent (reconciler report = 0 drift).
- `docker-compose up` from a clean clone works; CI is green.

Next step after approval: write the detailed implementation plan (writing-plans), then save this design to `docs/superpowers/specs/2026-11-24-seatrush-design.md` in the new repo.
