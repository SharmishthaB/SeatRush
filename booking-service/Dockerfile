# Runtime-only image (JRE, no compiler). Build the jar first: ./mvnw verify (or ./mvnw package)
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY target/booking-service-*.jar app.jar
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "app.jar"]
