# Runtime-only image (JRE, no compiler). Build the jar first: ./mvnw verify (or ./mvnw package)
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY target/inventory-service-*.jar app.jar
EXPOSE 8081
# Virtual threads run on "carrier" threads, one per CPU by default. Two stuck ones hung the service on 1 CPU (bug 020).
# shortcut: 16 makes that much less likely, not impossible; remove when Java fixes JDK-8371045.
ENTRYPOINT ["java", "-Djdk.virtualThreadScheduler.parallelism=16", "-jar", "app.jar"]
