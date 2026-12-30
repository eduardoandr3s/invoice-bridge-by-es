package es.invoicebridge;

import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
abstract class PostgresTestSupport {
    @Container
    static final PostgreSQLContainer database = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("bridge_test")
            .withUsername("bridge")
            .withPassword(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", database::getJdbcUrl);
        registry.add("spring.datasource.username", database::getUsername);
        registry.add("spring.datasource.password", database::getPassword);
        registry.add("bridge.admin-password", () -> "test-admin-password");
        registry.add("bridge.reader-password", () -> "test-reader-password");
    }
}
