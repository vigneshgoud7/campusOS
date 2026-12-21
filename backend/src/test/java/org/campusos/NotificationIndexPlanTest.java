package org.campusos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "CAMPUSOS_TEST_JDBC", matches = ".+")
class NotificationIndexPlanTest {
    private static final String JDBC = System.getenv("CAMPUSOS_TEST_JDBC");
    private static final String COUNT_UNREAD = """
            select count(*) from notifications where tenant_id=? and recipient_id=? and read_at is null
            """;
    private static final int NOTICES_PER_INBOX = 20_000;
    private static final int UNREAD_EVERY = 1_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Inbox(UUID tenant, UUID recipient) {}

    @Test
    void unreadCountUsesThePartialIndexAfterUpgradingV11() throws SQLException, IOException {
        String schema = "notification_plan_" + UUID.randomUUID().toString().replace("-", "");
        var config = Flyway.configure()
                .dataSource(JDBC, "campusos_migrator", System.getenv("CAMPUSOS_MIGRATION_PASSWORD"))
                .schemas(schema).cleanDisabled(false);
        var baseline = config.target("11").load();
        try {
            baseline.migrate();
            Inbox inbox;
            try (var owner = connect(schema, "postgres", "POSTGRES_PASSWORD")) {
                inbox = seedInbox(owner, "alder");
                seedInbox(owner, "birch");
                try (var statement = owner.createStatement()) {
                    statement.execute("vacuum (analyze) notifications");
                }
            }
            JsonNode before = explainUnreadCount(schema, inbox);

            var indexed = config.target("12").load();
            assertThat(indexed.migrate().migrationsExecuted).isOne();
            indexed.validate();
            JsonNode after = explainUnreadCount(schema, inbox);

            assertThat(before.toString()).doesNotContain("notifications_unread_by_recipient");
            assertThat(after.toString()).contains("notifications_unread_by_recipient");
            String evidence = System.getenv("CAMPUSOS_UNREAD_PLAN_FILE");
            if (evidence != null) {
                var report = JSON.createObjectNode();
                report.put("baselineVersion", 11);
                report.put("indexedVersion", 12);
                report.put("notificationsPerInbox", NOTICES_PER_INBOX);
                report.put("unreadPerInbox", NOTICES_PER_INBOX / UNREAD_EVERY);
                report.put("inboxes", 2);
                report.set("before", before);
                report.set("after", after);
                Files.writeString(Path.of(evidence), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
            }
        } finally {
            baseline.clean();
        }
    }

    private static Inbox seedInbox(Connection owner, String slug) throws SQLException {
        Inbox inbox;
        try (var identity = owner.prepareStatement("""
                with tenant as (
                    insert into institutions(slug,name,status) values (?,?,'ACTIVE') returning id
                ), person as (
                    insert into users(issuer,subject) values ('notification-plan',?) returning id
                )
                insert into memberships(tenant_id,user_id,display_name,status)
                select tenant.id,person.id,'Notification benchmark','ACTIVE' from tenant cross join person
                returning tenant_id,id
                """)) {
            identity.setString(1, slug);
            identity.setString(2, slug);
            identity.setString(3, slug);
            try (var row = identity.executeQuery()) {
                assertThat(row.next()).isTrue();
                inbox = new Inbox(row.getObject(1, UUID.class), row.getObject(2, UUID.class));
            }
        }
        try (var insert = forInbox(owner, """
                insert into notifications(tenant_id,recipient_id,event_id,sequence,read_at,summary)
                select ?,?,gen_random_uuid(),n,
                    case when n%?=0 then null else timestamptz '2026-01-01 00:00:00+00' end,
                    'Synthetic notification '||n from generate_series(1,?) n
                """, inbox)) {
            insert.setInt(3, UNREAD_EVERY);
            insert.setInt(4, NOTICES_PER_INBOX);
            assertThat(insert.executeUpdate()).isEqualTo(NOTICES_PER_INBOX);
        }
        return inbox;
    }

    private static JsonNode explainUnreadCount(String schema, Inbox inbox) throws SQLException {
        try (var runtime = connect(schema, "campusos_runtime", "CAMPUSOS_APP_PASSWORD")) {
            runtime.setAutoCommit(false);
            try (var scope = runtime.prepareStatement("select set_config('campusos.tenant_id',?,true)")) {
                scope.setString(1, inbox.tenant().toString());
                scope.execute();
            }
            try (var count = forInbox(runtime, COUNT_UNREAD, inbox); var row = count.executeQuery()) {
                assertThat(row.next()).isTrue();
                assertThat(row.getLong(1)).isEqualTo(NOTICES_PER_INBOX / UNREAD_EVERY);
            }
            try (var explain = forInbox(runtime, "explain (analyze,buffers,format json) " + COUNT_UNREAD, inbox);
                 var row = explain.executeQuery()) {
                assertThat(row.next()).isTrue();
                return JSON.readTree(row.getString(1));
            }
        }
    }

    private static Connection connect(String schema, String user, String passwordVariable) throws SQLException {
        var connection = DriverManager.getConnection(JDBC, user, System.getenv(passwordVariable));
        try {
            connection.setSchema(schema);
            return connection;
        } catch (SQLException error) {
            connection.close();
            throw error;
        }
    }

    private static PreparedStatement forInbox(Connection connection, String sql, Inbox inbox) throws SQLException {
        var statement = connection.prepareStatement(sql);
        statement.setObject(1, inbox.tenant());
        statement.setObject(2, inbox.recipient());
        return statement;
    }
}
