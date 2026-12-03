package dev.seatrush.baseline;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;

/**
 * A real, throwaway MySQL 8.4 for integration tests (decision 008).
 * @ServiceConnection makes Spring Boot point the app's datasource at this container,
 * so tests need no hardcoded URL or password.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    @Bean
    @ServiceConnection
    MySQLContainer mysql() {
        return new MySQLContainer("mysql:8.4");
    }
}
