# Devlog Index

## Decisions
- [001: Flash-sale ticketing as the project](decisions/001-flash-sale-ticketing-as-project.md): picked for a provable "zero oversell" claim.
- [002: Redis claim + Kafka saga, MySQL baseline](decisions/002-redis-claim-kafka-saga-with-mysql-baseline.md): approach B, measured against approach A.
- [003: Add Redis](decisions/003-add-redis-to-stack.md): atomic Lua claim and TTL holds.
- [004: Java 25 + Spring Boot 4](decisions/004-java-25-spring-boot-4.md): latest LTS, virtual threads.
- [005: Spring Boot over Quarkus/Micronaut](decisions/005-spring-boot-over-alternatives.md): job demand and learning resources.
- [006: Maven with wrapper](decisions/006-maven-with-wrapper.md): simple conventions, reproducible builds.

## Bugs
- [001: JAVA_HOME points to deleted JDK](bugs/001-java-home-points-to-deleted-jdk.md): Maven Wrapper couldn't find Java; fixed system variable.
- [002: mvnw not executable on Linux CI](bugs/002-mvnw-not-executable-on-linux-ci.md): Windows commit lost the executable bit; set with `git update-index --chmod=+x`.

## Other
- [learnings.md](learnings.md)
- [sessions.md](sessions.md)
