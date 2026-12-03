# SeatRush

A flash-sale ticketing backend whose core promise is: **a seat is never sold twice**, even when thousands of buyers click at once.

> Status: early. Project skeleton, shared event types and local infrastructure exist. No purchase service yet.

## Architecture (planned)
Waiting room → Redis atomic seat claim → Kafka-driven booking/payment pipeline → MySQL as the final guard. A simpler MySQL-row-lock version is built first as a measured baseline. Full design: `docs/superpowers/specs/2026-11-24-seatrush-design.md`.

## Tech stack (and why)
- **Java 25 (LTS) + Spring Boot 4.2.0**: current long-term-support Java with records, sealed types and virtual threads; Spring Boot is the industry-standard Java backend framework.
- **Maven via the Maven Wrapper**: simple conventions; the wrapper pins the Maven version so every machine builds the same way.
- **MySQL 8.4, Redis 7.4, Apache Kafka 4.1 (KRaft)**: run locally in Docker Compose. Why each is used: see `docs/devlog/decisions/`.

## Setup
Prerequisites: JDK 25 (with `JAVA_HOME` pointing to it) and Docker Desktop.

1. Check Java: `.\mvnw.cmd -v` (Windows) or `./mvnw -v` should show Java 25. If it complains about `JAVA_HOME`, see `docs/devlog/bugs/001-java-home-points-to-deleted-jdk.md`.
2. Create your secrets file: copy `.env.example` to `.env` and choose passwords.
3. Start infrastructure: `docker compose up -d`, then `docker compose ps` should show mysql, redis and kafka as `healthy`.

## Run tests
`.\mvnw.cmd test` (Windows) or `./mvnw test`

CI: GitHub Actions (`.github/workflows/ci.yml`) runs `./mvnw -B verify` on every push and pull request.

## Project log
Decisions, bugs and learnings are recorded in `docs/devlog/` (index: `docs/devlog/README.md`).
