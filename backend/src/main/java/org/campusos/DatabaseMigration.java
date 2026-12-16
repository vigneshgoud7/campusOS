package org.campusos;

import org.flywaydb.core.Flyway;

/** One-shot deployment entry point. The web process never receives the migration login. */
public final class DatabaseMigration {
    private DatabaseMigration() {}

    public static void main(String[] args) {
        var flyway = Flyway.configure()
                .dataSource(System.getenv("CAMPUSOS_JDBC"), "campusos_migrator",
                        System.getenv("CAMPUSOS_MIGRATION_PASSWORD"))
                .schemas("campusos")
                .load();
        flyway.migrate();
        flyway.validate();
    }
}
