## Project Goal
This is an interview-ready portfolio project. The owner must be able to explain and defend every line in a technical interview. Optimize for understanding and defensibility, not speed or cleverness.

## Project Anchors
- What: SeatRush, a flash-sale ticketing backend that never sells a seat twice.
- Stack: Java 25 (LTS), Spring Boot 4.x, Maven, MySQL 8.4, Redis, Apache Kafka, Docker Compose, GitHub Actions.
- Design spec: `docs/superpowers/specs/2026-11-24-seatrush-design.md`
- Current plan: `docs/superpowers/plans/2026-11-24-seatrush-m1-m2-foundation-baseline.md`
- Commands (fill in as they come to exist):
  - Start infra: `docker compose up -d` (needs `.env`, copy from `.env.example`; Docker Desktop must be running)
  - Build + test: `.\mvnw.cmd verify` (Windows) / `./mvnw verify` (runs unit + `*IT` integration tests; Docker must be running for Testcontainers)
  - Run baseline service: `.\mvnw.cmd package -DskipTests`, then `docker compose up -d --build` (port 8080)
  - Load test: see `loadtest/README.md` (k6 via Docker, stack must be up)

## Truthfulness (applies to every log, doc, bullet, and answer)
Only record what actually happened in this project. Never invent, exaggerate, or guess. Numbers must come from `docs/metrics.md`. If something is unconfirmed, label it "Suspected" or "not measured".

## Project Logging (MANDATORY)
While we build, keep a running log in `docs/devlog/` as Markdown files. Write each entry at the moment the event happens, in the same turn. Never batch it for later and never wait for me to ask.

### Folder structure
- `docs/devlog/decisions/` : architecture and design decisions (one file per decision)
- `docs/devlog/bugs/` : bugs and fixes (one file per bug)
- `docs/devlog/learnings.md` : short running list of new concepts or gotchas (append only)
- `docs/devlog/sessions.md` : when I say "wrap up", append what we built, what is half-done, open bugs, and the next step
- `docs/devlog/README.md` : index with a one-line summary and link for every entry (update on every new entry)

### File naming
`NNN-short-kebab-title.md`, where NNN is a zero-padded counter within the folder.
Examples: `001-use-kafka-over-rabbitmq.md`, `003-null-pointer-in-auth-filter.md`

### When to log a DECISION
Any time we choose between approaches: tech stack, database, schema, API design, folder structure, library, caching, auth, deployment, or when we reject an option.

Template:
# NNN: <title>
- Date:
- Status: Accepted | Superseded by NNN
- Context: what problem were we solving?
- Options considered: at least 2, with pros and cons
- Decision: what we chose
- Why (trade-offs): why this beat the alternatives
- Consequences: what this makes easier or harder later
- Interview angle: one plain-language way to explain this, using the right technical keywords

### When to log a BUG
Any time something breaks and we fix it (errors, failed tests, wrong behavior, config issues).

Template:
# NNN: <title>
- Date:
- Symptom: what we saw (include the exact error message)
- Root cause: the real reason, not just the surface
- Fix: what we changed (file and function names)
- How we found it: debugging steps
- Prevention: test or check added so it does not return
- Interview angle: how I would explain this bug and fix in 30 seconds

### Logging rules
1. Be specific: real file names, real error text.
2. After writing an entry, add it to `docs/devlog/README.md` and mention the file path in one line in your reply.
3. If a decision changes an earlier one, mark the old one "Superseded by NNN" instead of deleting it.

## Explain As You Build
1. Before writing non-trivial code, state in 2-3 lines what you are about to build and why.
2. Explain in plain language, but keep the correct technical terms (for example: idempotency, race condition, connection pooling, eventual consistency). Define each term in one line the first time it appears.
3. Prefer the simple, standard approach over a clever one. If you choose a complex approach, say why the simple one is not enough.
4. Do not add libraries, frameworks, or patterns I cannot explain. Ask me first. Exception: test-only libraries bundled with `spring-boot-starter-test` (JUnit 5, AssertJ, Mockito) need no approval, but explain them the first time they appear.

## Ask Before Deciding
Before any major choice (database, framework, architecture, auth, deployment, new dependency), stop and give me 2-3 options with trade-offs. I choose, then you log it as a decision. Do not silently pick.

## Scope Control
Build the smallest version that works first, then iterate. No extra features, refactors, or "improvements" I did not ask for. If you see something worth changing, suggest it and wait.

## Testing
- Write tests alongside every feature (unit tests for logic, integration tests for APIs and database).
- Run the tests before saying a task is done, and report the actual result.
- Never claim "all tests pass" without running them.
- For every bug fixed, add a regression test.

## Code Quality
- Meaningful names, small functions, comments only for the "why".
- Handle errors explicitly. No empty catch blocks, no silent failures.
- Input validation at every boundary (API, user input, external calls).
- Config and secrets come from environment variables, never hardcoded.

## Git Hygiene
- Small, focused commits with clear messages (Conventional Commits: feat:, fix:, docs:, refactor:, test:).
- One logical change per commit. Never commit secrets, .env files, or build artifacts.
- Do not add Claude as a contributor or co-author. Never add a `Co-Authored-By: Claude` trailer, and never add "Generated with Claude Code" or similar lines to commit messages or PR descriptions.
- Do not commit or push unless I ask.
- Line endings: the repo uses LF via `.gitattributes` (`* text=auto eol=lf`); do not commit CRLF changes.

## Metrics: Measured Only
Never write a number (latency, throughput, accuracy, test coverage, users, cost) unless we actually measured it. When we measure something, record it in `docs/metrics.md`: the command or tool used, the dataset or load, the date, the machine (CPU, RAM, OS, whether services ran in Docker), and the result. If not measured, write "not measured".

## Documentation
Keep these current as we build:
- `README.md`: what it does, architecture overview, setup steps, how to run tests, tech stack with reasons.
- `docs/architecture.md`: components, data flow, and a Mermaid diagram.
- `docs/known-limitations.md`: honest list of shortcuts, gaps, and "what I would do next".

## Interview Prep Files
- `docs/interview/qa.md` (append only): after each feature or decision, add 2-3 hard follow-up questions an interviewer might ask, with short answers. Focus on scale ("what breaks at 10x?"), trade-offs ("why X over Y?"), and testing ("how did you verify this?"). Do not repeat the devlog "Interview angle" lines.
- `docs/interview/resume-bullets.md`: after a feature is finished and working, add a draft bullet: "Action verb + what + how (tech) + measured result". Mark each "Verified" or "Draft: needs measurement".

## Mock Interview Mode
When I say "grill me on <feature>", act as a senior interviewer: ask one question at a time, wait for my answer, then tell me what was strong, what was missing, and what keywords I should have used. Base questions only on this codebase.

## Definition of Done
A task is done only when: code works, tests pass (actually run), the devlog entry is written, README or architecture doc is updated if affected, and you have told me what to review.