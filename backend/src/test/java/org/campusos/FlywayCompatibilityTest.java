package org.campusos;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.assertThat;

class FlywayCompatibilityTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "CAMPUSOS_TEST_JDBC", matches = ".+")
    void migratesAndValidatesAnIsolatedProbeSchema() {
        var flyway = Flyway.configure()
                .dataSource(System.getenv("CAMPUSOS_TEST_JDBC"), "postgres", System.getenv("POSTGRES_PASSWORD"))
                .schemas("compat_" + UUID.randomUUID().toString().replace("-", ""))
                .locations("classpath:compatibility")
                .cleanDisabled(false)
                .load();
        try {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            flyway.validate();
            assertThat(flyway.migrate().migrationsExecuted).isZero();
        } finally {
            flyway.clean();
        }
    }
}
