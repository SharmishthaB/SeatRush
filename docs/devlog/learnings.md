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
