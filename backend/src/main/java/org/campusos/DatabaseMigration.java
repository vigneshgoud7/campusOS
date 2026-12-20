package org.campusos;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/** One-shot deployment entry point. The web process never receives the migration login. */
public final class DatabaseMigration {
    private DatabaseMigration() {}

    public static void main(String[] args) throws SQLException {
        var configuration = Flyway.configure()
                .dataSource(System.getenv("CAMPUSOS_JDBC"), "campusos_migrator",
                        System.getenv("CAMPUSOS_MIGRATION_PASSWORD"))
                .schemas("campusos");
        boolean upgradingWorkspaceBranch = reconcileWorkspacePreferences(configuration.getDataSource());
        var flyway = configuration.outOfOrder(upgradingWorkspaceBranch).load();
        flyway.migrate();
        flyway.validate();
    }

    /**
     * Two development branches used version 8. The preferences script keeps its
     * original checksum at version 10, so retain the exact applied history row
     * and allow the reservation and maintenance versions to run after it.
     */
    private static boolean reconcileWorkspacePreferences(DataSource dataSource) throws SQLException {
        try (var db = dataSource.getConnection(); var sql = db.createStatement()) {
            try (var table = sql.executeQuery("select to_regclass('campusos.flyway_schema_history') is not null")) {
                if (!table.next() || !table.getBoolean(1)) return false;
            }
            sql.executeUpdate("""
                    update campusos.flyway_schema_history
                    set version='10', script='V10__workspace_preferences.sql'
                    where version='8' and script='V8__workspace_preferences.sql'
                      and description='workspace preferences' and checksum=95153606 and success
                      and not exists (select from campusos.flyway_schema_history where version='10')
                    """);
            try (var history = sql.executeQuery("""
                    select exists(select from campusos.flyway_schema_history
                         where version='10' and script='V10__workspace_preferences.sql' and checksum=95153606 and success)
                     and (select count(*) from campusos.flyway_schema_history where version in ('8','9') and success)<2
                    """)) {
                return history.next() && history.getBoolean(1);
            }
        }
    }
}
