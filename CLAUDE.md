# SeatRush

Interview-ready portfolio project. The owner must be able to explain and defend every line in a technical interview. Optimize for understanding and defensibility, not speed or cleverness.

## Project Anchors
- What: a flash-sale ticketing backend that never sells a seat twice.
- Stack: Java 25 (LTS), Spring Boot 4.x, Maven, MySQL 8.4, Redis, Apache Kafka, Docker Compose, GitHub Actions.
- Modules: `common` (messages, outbox, Kafka error handling), `baseline-service` (port 8080, MySQL row locks), `inventory-service` (port 8081, Redis claim, final sale, reconciler that repairs Redis from MySQL), `booking-service` (port 8082, saga orchestrator), `payment-service` (port 8083, mock), `waiting-room-service` (port 8084, Redis queue), `admission` (token and rate limit shared by the waiting room and inventory).
- Spec and milestones: `docs/superpowers/specs/2026-11-24-seatrush-design.md`. Plans: `docs/superpowers/plans/`. M1-M6 are built.
- Where we left off: last entry in `docs/devlog/sessions.md`.

## Commands
Docker Desktop must be running. On Windows use `.\mvnw.cmd`, elsewhere `./mvnw`.
- Build + all tests: `.\mvnw.cmd verify`
- Run the stack: `.\mvnw.cmd package -DskipTests`, then `docker compose up -d --build` (needs `.env`, copied from `.env.example`)
- End-to-end saga check (stack running): `bash scripts/saga-smoke.sh`
- Recovery check (stack running, empties the local Redis): `bash scripts/chaos.sh`
- Dashboard: `docker compose --profile monitoring up -d`, then http://localhost:3000/d/seatrush
- Load test: see `loadtest/README.md`

## Working Style
- Before non-trivial code, say in 2-3 lines what you are about to build and why.
- Use plain language with the correct technical terms. Define each term in one line the first time it appears.
- Prefer the simple, standard approach. If you choose a complex one, say why the simple one is not enough.
- Before any major choice (database, framework, architecture, auth, deployment, new dependency or pattern), stop and give 2-3 options with trade-offs. I choose, then you log it. Exception: libraries bundled with `spring-boot-starter-test` need no approval, but explain them on first use.
- Build the smallest version that works. No extra features, refactors or "improvements" I did not ask for: suggest them and wait.

## Truthfulness
Applies to every log, doc, bullet and answer. Only record what actually happened. Never invent, exaggerate or guess. Label unconfirmed things "Suspected" or "not measured". Numbers must come from `docs/metrics.md`, where every measurement is recorded with: command or tool, load or dataset, date, machine (CPU, RAM, OS, whether services ran in Docker), and result.

## Code and Tests
- Meaningful names, small functions, comments only for the "why".
- Handle errors explicitly: no empty catch blocks, no silent failures.
- Validate input at every boundary (API, user input, external calls).
- Config and secrets come from environment variables, never hardcoded.
- Write tests alongside every feature: unit tests for logic, integration tests for APIs and database. Add a regression test for every bug fixed.

## Git
- Commit or push only when I ask.
- Small commits, one logical change each, Conventional Commits (`feat:`, `fix:`, `refactor:`, `test:`, `perf:`, `ci:`, `chore:`).
- Never use a `docs:` commit. Commit doc changes with the code they describe; use `chore:` if they stand alone.
- Never commit secrets, `.env` files, build artifacts or CRLF line endings.
- Never credit Claude: no `Co-Authored-By: Claude` trailer and no "Generated with Claude Code" line in commits or PRs.

## Project Log (MANDATORY)
Log in `docs/devlog/` in the same turn the event happens. Never batch entries or wait for me to ask. Use real file names and exact error text. Add each entry to the index `docs/devlog/README.md` (one-line summary + link) and mention its path in your reply.

- `decisions/NNN-short-title.md`: any time we choose between approaches or reject an option (stack, schema, API, structure, library, caching, auth, deployment). If it replaces an earlier decision, mark the old one "Superseded by NNN"; don't delete it.
- `bugs/NNN-short-title.md`: any time something breaks and we fix it.
- `learnings.md` (append only): new concepts and gotchas.
- `sessions.md`: when I say "wrap up", append what we built, what is half-done, open bugs and the next step.

NNN is a zero-padded counter per folder. Start each file with `# NNN: <title>`, then these fields as bullets:
- Decision: Date, Status (Accepted | Superseded by NNN), Context, Options considered (at least 2, with pros and cons), Decision, Why (trade-offs), Consequences, Interview angle (plain language, right keywords).
- Bug: Date, Symptom (exact error), Root cause (the real reason), Fix (files and functions), How we found it, Prevention (test or check), Interview angle (30 seconds).

## Docs to Keep Current
- `README.md`: what it does, architecture overview, setup, tests, stack with reasons.
- `docs/architecture.md`: components, data flow, Mermaid diagrams.
- `docs/known-limitations.md`: honest shortcuts, gaps, and what I would do next.
- `docs/interview/qa.md` (append only): after each feature or decision, 2-3 hard follow-up questions with short answers on scale, trade-offs and testing. Don't repeat the devlog "Interview angle" lines.
- `docs/interview/resume-bullets.md`: after a feature works, a bullet as "Action verb + what + how (tech) + measured result", marked "Verified" or "Draft: needs measurement".

## Mock Interview Mode
When I say "grill me on <feature>", act as a senior interviewer. Ask one question at a time and wait for my answer. Then say what was strong, what was missing, and which keywords I should have used. Base questions only on this codebase.

## Definition of Done
The code works, tests were actually run and pass (report the result), the devlog and affected docs are updated, and you have told me what to review.
