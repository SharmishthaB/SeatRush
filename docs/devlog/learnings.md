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
