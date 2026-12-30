package org.campusos;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledIfEnvironmentVariable(named = "CAMPUSOS_TEST_JDBC", matches = ".+")
class DatabaseSchemaTest {
    private static final String URL = System.getenv("CAMPUSOS_TEST_JDBC");
    private static final String SCHEMA = "schema_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String SLOT = "[2027-01-05 10:00Z,2027-01-05 11:00Z)";
    private static Flyway flyway;
    private static UUID alderInstitution;
    private static UUID birchInstitution;

    @BeforeAll
    static void migrateAndUpgrade() throws SQLException {
        var config = Flyway.configure().dataSource(URL, "campusos_migrator", System.getenv("CAMPUSOS_MIGRATION_PASSWORD"))
                .schemas(SCHEMA).cleanDisabled(false);
        flyway = config.target("2").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        try (var admin = connect("postgres", "POSTGRES_PASSWORD")) {
            alderInstitution = id(admin, "insert into institutions(slug,name,status) values ('alder','Alder','ACTIVE') returning id");
            birchInstitution = id(admin, "insert into institutions(slug,name,status) values ('birch','Birch','ACTIVE') returning id");
            admin.commit();
        }
        flyway = config.target("latest").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(16);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    @AfterAll
    static void cleanOwnSchema() {
        if (flyway != null) flyway.clean();
    }

    private static org.campusos.workflow.WorkflowDesk workflow(Connection connection) {
        var source = new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true);
        var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(source);
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        return new org.campusos.workflow.WorkflowDesk(jdbc, mapper, new org.campusos.audit.AdminAudit(jdbc,mapper), reservations(connection));
    }

    private static org.campusos.reservation.ReservationDesk reservations(Connection connection) {
        var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        return new org.campusos.reservation.ReservationDesk(jdbc,mapper,new org.campusos.audit.AdminAudit(jdbc,mapper));
    }

    private static org.campusos.maintenance.MaintenanceDesk maintenance(Connection connection) {
        var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        return new org.campusos.maintenance.MaintenanceDesk(jdbc,mapper,new org.campusos.audit.AdminAudit(jdbc,mapper));
    }

    private static org.campusos.authorization.ScopedRoles scopedRoles(Connection connection) {
        var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
        return new org.campusos.authorization.ScopedRoles(jdbc);
    }

    @Test
    void workflowPublicationPinningAndConcurrentReplay() throws Exception {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        UUID tenant = alderInstitution;
        UUID requester, reviewer;
        try (var admin = connect("postgres", "POSTGRES_PASSWORD")) {
            var actors = new ArrayList<UUID>();
            for (int i=0;i<2;i++) {
                var user = id(admin,"insert into users(issuer,subject) values ('workflow-test',?) returning id",UUID.randomUUID().toString());
                actors.add(id(admin,"insert into memberships(tenant_id,user_id,status,display_name) values (?,?,'ACTIVE','Tester') returning id",tenant,user));
            }
            requester=actors.getFirst(); reviewer=actors.getLast();
            admin.commit();
        }
        org.campusos.workflow.WorkflowDesk.ReviewerLookup resolve = (role,scope,dept,club,owner,candidate) -> reviewer;
        UUID taskId;
        UUID requestId;
        try (var app=runtime()) {
            context(app,tenant);
            var desk=workflow(app);
            var definition=desk.create(tenant,"Review test",null);
            var graph=json.readTree(org.campusos.workflow.ApprovalGraph.DEFAULT.replace("DEPARTMENT","INSTITUTION"));
            var v1=desk.publishGraph(tenant,reviewer,definition,0,graph);
            assertThat(v1.number()).isOne();
            var submission=new org.campusos.workflow.WorkflowDesk.Submission(definition,null,null,"Test",null,"first",null);
            var request=desk.submit(tenant,requester,submission,resolve);
            requestId=request.id();
            assertThat(desk.submit(tenant,requester,submission,resolve).id()).isEqualTo(requestId);
            var blocked=desk.submit(tenant,requester,new org.campusos.workflow.WorkflowDesk.Submission(
                    definition,null,null,"Unstaffed",null,"blocked",null),(role,scope,dept,club,owner,candidate)->null);
            var waitingNode=desk.inbox(tenant,reviewer,true).stream().filter(t->t.requestId().equals(blocked.id())).findFirst().orElseThrow();
            assertThat(waitingNode.unstaffed()).isTrue();
            desk.assignWaiting(tenant,waitingNode.executionId(),resolve);
            var staffed=desk.inbox(tenant,reviewer,false).stream().filter(t->t.requestId().equals(blocked.id())).findFirst().orElseThrow();
            var rejected=desk.decide(tenant,reviewer,staffed.id(),
                    new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L,"REJECT","Unavailable","reject"),resolve);
            assertThat(rejected.state()).isEqualTo("REJECTED");
            var first=desk.inbox(tenant,reviewer,false).getFirst();
            var returned=desk.decide(tenant,reviewer,first.id(),
                    new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L,"RETURN","Add a note","return"),resolve);
            var simple=json.readTree("{\"nodes\":[{\"id\":\"s\",\"type\":\"START\"},{\"id\":\"e\",\"type\":\"END\"}],\"edges\":[{\"from\":\"s\",\"to\":\"e\"}]}");
            var stale=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    ()->desk.publishGraph(tenant,reviewer,definition,0,simple));
            assertThat(stale.getStatusCode().value()).isEqualTo(409);
            desk.saveDraft(tenant,definition,1,simple);
            assertThat(desk.publishGraph(tenant,reviewer,definition,2,null).number()).isEqualTo(2);
            var revised=new org.campusos.workflow.WorkflowDesk.Submission(definition,null,null,"Updated","Note","revision",returned.version());
            var waiting=desk.resubmit(tenant,requester,requestId,revised,resolve);
            assertThat(waiting.publication()).isOne();
            assertThat(waiting.state()).isEqualTo("IN_REVIEW");
            assertThat(desk.resubmit(tenant,requester,requestId,revised,resolve)).isEqualTo(waiting);
            var fresh=desk.submit(tenant,requester,new org.campusos.workflow.WorkflowDesk.Submission(definition,null,null,"New",null,"second",null),resolve);
            assertThat(fresh.publication()).isEqualTo(2);
            assertThat(fresh.state()).isEqualTo("COMPLETED");
            taskId=desk.inbox(tenant,reviewer,false).getFirst().id();
            app.commit();
        }
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(4)) {
            var futures=new ArrayList<Future<String>>();
            for(int i=0;i<4;i++) {
                String key="decision-"+(i%2);
                futures.add(executor.submit(()->{
                try(var app=runtime()) {
                    context(app,tenant);
                    start.await();
                    var result=workflow(app).decide(tenant,reviewer,taskId,
                            new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L,"APPROVE",null,key),resolve);
                    app.commit();
                    return result.state();
                } catch (org.springframework.web.server.ResponseStatusException conflict) {
                    assertThat(conflict.getStatusCode().value()).isEqualTo(409);
                    return "STALE";
                }
                }));
            }
            start.countDown();
            var outcomes=new ArrayList<String>();
            for(var future:futures) outcomes.add(future.get(20,TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder("COMPLETED","COMPLETED","STALE","STALE");
        }
        try(var app=runtime()) {
            context(app,tenant);
            assertThat(value(app,"select count(*) from decisions where task_id=?",taskId)).isEqualTo("1");
            assertThat(value(app,"select count(*) from request_revisions where request_id=?",requestId)).isEqualTo("2");
            assertThat(value(app,"select count(*) from audit_events where target_id=? and action='TASK_DECIDED'",taskId)).isEqualTo("1");
            expectFailure(app,"42501","update workflow_versions set graph='{}' returning id");
        }
    }

    private static Connection connect(String role, String passwordVar) throws SQLException {
        var connection = DriverManager.getConnection(URL, role, System.getenv(passwordVar));
        connection.setSchema(SCHEMA);
        connection.setAutoCommit(false);
        return connection;
    }

    private static Connection runtime() throws SQLException {
        return connect("campusos_runtime", "CAMPUSOS_APP_PASSWORD");
    }

    private static void context(Connection db, UUID tenant) throws SQLException {
        value(db, "select set_config('campusos.tenant_id', ?, true)", tenant.toString());
    }

    private static String value(Connection db, String sql, Object... parameters) throws SQLException {
        try (var query = db.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) query.setObject(i + 1, parameters[i]);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getString(1);
            }
        }
    }

    private static UUID id(Connection db, String sql, Object... parameters) throws SQLException {
        return UUID.fromString(value(db, sql, parameters));
    }

    private static void expectFailure(Connection db, String sqlState, String sql, Object... parameters) throws SQLException {
        var before = db.setSavepoint();
        var failure = assertThrows(SQLException.class, () -> value(db, sql, parameters));
        assertThat(failure.getSQLState()).isEqualTo(sqlState);
        db.rollback(before);
    }

    private static UUID campus(Connection db, UUID tenant) throws SQLException {
        return id(db, "insert into campuses(tenant_id,name,iana_zone) values (?,?,'Asia/Kolkata') returning id",
                tenant, "Campus " + UUID.randomUUID());
    }

    @Test
    void bootstrapRequiresMatchingEnabledIdentityAndLiveMembership() throws SQLException {
        String issuer = "https://fixtures.example.invalid";
        String subject = UUID.randomUUID().toString();
        try (var admin = connect("postgres", "POSTGRES_PASSWORD"); var app = runtime()) {
            UUID user = id(admin, "insert into users(issuer,subject) values (?,?) returning id", issuer, subject);
            UUID tenant = id(admin, "insert into institutions(slug,name,status) values (?, 'Private', 'ACTIVE') returning id", subject);
            UUID member = id(admin, "insert into memberships(tenant_id,user_id,status,display_name) values (?,?,'ACTIVE','Member') returning id", tenant, user);
            admin.commit();
            String lookup = "select count(institution_id) from own_memberships(?,?)";
            assertThat(value(app, lookup, issuer, subject)).isEqualTo("1");
            assertThat(value(app, lookup, "different-issuer", subject)).isEqualTo("0");
            assertThat(value(app, lookup, issuer, UUID.randomUUID().toString())).isEqualTo("0");
            app.commit();
            value(admin, "update memberships set valid_until=now() where id=? returning id", member);
            admin.commit();
            assertThat(value(app, lookup, issuer, subject)).isEqualTo("0");
            app.commit();
            value(admin, "update memberships set valid_until=null where id=? returning id", member);
            value(admin, "update institutions set status='SUSPENDED' where id=? returning id", tenant);
            admin.commit();
            assertThat(value(app, lookup, issuer, subject)).isEqualTo("0");
            value(admin, "update users set enabled=false where id=? returning id", user);
            admin.commit();
            assertThat(value(app, "select count(*) from own_memberships(?,?)", issuer, subject)).isEqualTo("0");
        }
    }

    @Test
    void runtimePoliciesCoverEveryTenantTableAndFollowTransactionLifetime() throws SQLException {
        try (var db = runtime()) {
            assertThat(value(db, """
                    select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace
                    where n.nspname=current_schema() and c.relkind='r' and c.relname <> 'flyway_schema_history'
                    """)).isEqualTo("50");
            assertThat(value(db, """
                    select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace
                    where n.nspname=current_schema() and c.relrowsecurity and c.relforcerowsecurity
                      and c.relowner <> current_user::regrole and exists
                      (select from pg_policy p where p.polrelid=c.oid and p.polqual is not null
                       and (c.relname='institutions' or p.polwithcheck is not null))
                    """)).isEqualTo("44");
            assertThat(value(db, "select rolsuper or rolbypassrls from pg_roles where rolname=current_user")).isEqualTo("f");
            assertThat(value(db, "select count(*) from institutions")).isEqualTo("0");
            expectFailure(db, "42501", "select count(*) from users");
            expectFailure(db, "42501", "select count(*) from platform_audit_events");
            expectFailure(db, "42501", "select count(*) from flyway_schema_history");
            context(db, birchInstitution);
            UUID birchCampus = campus(db, birchInstitution);
            UUID birchDept = id(db,"insert into departments(tenant_id,campus_id,name) values (?,?,'Design') returning id",
                    birchInstitution,birchCampus);
            UUID programme = id(db,"insert into academic_units(tenant_id,department_id,kind,name) values (?,?,'PROGRAMME','Arts') returning id",
                    birchInstitution,birchDept);
            expectFailure(db,"23503","insert into academic_units(tenant_id,department_id,kind,name,parent_id) values (?,?,'SECTION','A',?) returning id",
                    birchInstitution,birchDept,programme);
            db.commit();
            assertThat(value(db, "select count(*) from campuses")).isEqualTo("0");
            expectFailure(db, "42501", "insert into campuses(tenant_id,name,iana_zone) values (?,'Hidden','UTC') returning id", birchInstitution);
            context(db, alderInstitution);
            assertThat(value(db, "select slug from institutions")).isEqualTo("alder");
            assertThat(value(db, "select count(*) from campuses where id=?", birchCampus)).isEqualTo("0");
            assertThat(value(db,"select count(*) from academic_units where id=?",programme)).isEqualTo("0");
            expectFailure(db,"23503","insert into academic_departments(tenant_id,department_id,code) values (?,?,'ART') returning department_id",
                    alderInstitution,birchDept);
            assertThat(value(db, """
                    with changed as (update campuses set name='Moved' where id=? returning id)
                    select count(*) from changed
                    """, birchCampus)).isEqualTo("0");
            UUID ownCampus = campus(db, alderInstitution);
            expectFailure(db, "42501", "update campuses set tenant_id=? where id=? returning id", birchInstitution, ownCampus);
            expectFailure(db, "23503", "insert into departments(tenant_id,campus_id,name) values (?,?,'Computing') returning id",
                    alderInstitution, birchCampus);
            db.rollback();
            assertThat(value(db, "select count(*) from institutions")).isEqualTo("0");
        }
    }

    @Test
    void privateProfileRequiresBothCollegeAndOwner() throws SQLException {
        try (var db=runtime()) {
            context(db,alderInstitution);
            UUID member=lab(db).member();
            String insert="""
                    insert into personal_profiles(tenant_id,member_id,preferred_name,contact_email,phone,interests)
                    values (?,?,'Learner','','','') returning member_id
                    """;
            expectFailure(db,"42501",insert,alderInstitution,member);
            String bind="select set_config('campusos.profile_member',?,true)";
            value(db,bind,member.toString());
            assertThat(id(db,insert,alderInstitution,member)).isEqualTo(member);
            assertThat(value(db,"select preferred_name from personal_profiles")).isEqualTo("Learner");
            value(db,bind,UUID.randomUUID().toString());
            assertThat(value(db,"select count(*) from personal_profiles")).isEqualTo("0");
            assertThat(value(db,"with u as (update personal_profiles set phone='' returning member_id) select count(*) from u")).isEqualTo("0");
            value(db,bind,member.toString());
            context(db,birchInstitution);
            assertThat(value(db,"select count(*) from personal_profiles")).isEqualTo("0");
            db.rollback();
        }
    }

    private record Lab(UUID resource, UUID policy, UUID member, UUID workflow) {
        UUID reservation(Connection db, String slot) throws SQLException {
            UUID request = id(db, "insert into requests(tenant_id,requester_id,workflow_version_id,state) values (?,?,?,'IN_REVIEW') returning id",
                    alderInstitution, member, workflow);
            return id(db, """
                    insert into reservations(tenant_id,request_id,resource_id,policy_id,requested_slot,state)
                    values (?,?,?,?,?::tstzrange,'REQUESTED') returning id
                    """, alderInstitution, request, resource, policy, slot);
        }
    }

    private static Lab lab(Connection db) throws SQLException {
        UUID tenant = alderInstitution;
        UUID user;
        try (var admin = connect("postgres", "POSTGRES_PASSWORD")) {
            user = id(admin, "insert into users(issuer,subject) values ('fixture',?) returning id", UUID.randomUUID().toString());
            admin.commit();
        }
        UUID member = id(db, "insert into memberships(tenant_id,user_id,status,display_name) values (?,?,'ACTIVE','Tester') returning id", tenant, user);
        UUID definition = id(db, "insert into workflow_definitions(tenant_id,name,draft_graph) values (?,'Lab booking','{}') returning id", tenant);
        UUID workflow = id(db, "insert into workflow_versions(tenant_id,definition_id,number,graph,publisher_id) values (?,?,1,'{}',?) returning id", tenant, definition, member);
        UUID resource = id(db, "insert into resources(tenant_id,campus_id,type,name,capacity,status) values (?,?,'LAB','Lab',1,'ACTIVE') returning id", tenant, campus(db, tenant));
        UUID policy = id(db, "insert into resource_policies(tenant_id,resource_id,revision,rules,effective_at) values (?,?,1,'{}',now()) returning id", tenant, resource);
        return new Lab(resource, policy, member, workflow);
    }

    private static final String ALLOCATE = """
            insert into allocations(tenant_id,resource_id,reservation_id,slot)
            values (?,?,?,?::tstzrange) returning id
            """;

    @Test
    void ticketLinkedOutagesMustUseTheTicketsResource() throws SQLException {
        try (var db = runtime()) {
            context(db, alderInstitution);
            Lab lab = lab(db);
            UUID other = id(db, """
                    insert into resources(tenant_id,campus_id,type,name,capacity,status)
                    select tenant_id,campus_id,'LAB','Second laboratory',1,'ACTIVE'
                    from resources where tenant_id=? and id=? returning id
                    """, alderInstitution, lab.resource());
            UUID ticket = id(db, """
                    insert into maintenance_tickets(tenant_id,reporter_id,campus_id,resource_id,category,
                                                    description,priority,severity,state)
                    select tenant_id,?,campus_id,id,'EQUIPMENT','Fault reported','NORMAL','MODERATE','OPEN'
                    from resources where tenant_id=? and id=? returning id
                    """, lab.member(), alderInstitution, lab.resource());
            String close = """
                    insert into resource_closures(tenant_id,resource_id,ticket_id,slot,reason)
                    values (?,?,?,?::tstzrange,'Repair') returning id
                    """;
            expectFailure(db, "23503", close, alderInstitution, other, ticket, SLOT);
            id(db, close, alderInstitution, lab.resource(), ticket, SLOT);
            id(db, close, alderInstitution, other, null, SLOT);
            db.rollback();
        }
    }

    @Test
    void explainResourceLookupAsTheRuntimeRole() throws Exception {
        UUID site;
        try (var db = runtime()) {
            context(db, alderInstitution);
            site = campus(db, alderInstitution);
            try (var seed = db.prepareStatement("""
                    insert into resources(tenant_id,campus_id,type,name,capacity,status)
                    select ?,?,case when i % 100 = 0 then 'LAB' else 'ROOM' end,
                           'Fixture ' || i,1,'ACTIVE' from generate_series(1,4000) as i
                    """)) {
                seed.setObject(1, alderInstitution);
                seed.setObject(2, site);
                assertThat(seed.executeUpdate()).isEqualTo(4000);
            }
            db.commit();
        }
        try (var admin = connect("postgres", "POSTGRES_PASSWORD"); var stmt = admin.createStatement()) {
            stmt.execute("analyze resources");
            admin.commit();
        }
        try (var db = runtime()) {
            context(db, alderInstitution);
            String plan = value(db, """
                    explain (analyze, buffers, format json) select id from resources
                    where tenant_id=? and campus_id=? and type='LAB' order by id limit 10
                    """, alderInstitution, site);
            assertThat(plan).contains("Execution Time");
            String evidence = System.getenv("CAMPUSOS_PLAN_FILE");
            if (evidence != null) Files.writeString(Path.of(evidence), plan);
        }
    }

    @Test
    void failedOutboxInsertRollsBackFinalApprovalAndAllocation() throws SQLException {
        UUID tenant=alderInstitution;
        UUID reviewer, task, request;
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        try (var db=runtime()) {
            context(db,tenant);
            var lab=lab(db);
            reviewer=lab(db).member();
            var desk=workflow(db);
            UUID definition=desk.create(tenant,"Rollback test",null);
            desk.publishGraph(tenant,reviewer,definition,0,json.readTree(org.campusos.workflow.ApprovalGraph.DEFAULT.replace("DEPARTMENT","INSTITUTION")));
            var rule=new org.campusos.reservation.ReservationDesk.Rules(definition,0,24,90,0,30);
            UUID resource=reservations(db).create(tenant,reviewer,new org.campusos.reservation.ReservationDesk.ResourceEdit(
                    campus(db,tenant),null,null,"Camera","EQUIPMENT",1,rule));
            var start=java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(2).atTime(8,0).atOffset(java.time.ZoneOffset.UTC);
            var booking=new org.campusos.reservation.ReservationDesk.Slot(resource,start,start.plusMinutes(30));
            var submitted=desk.submit(tenant,lab.member(),new org.campusos.workflow.WorkflowDesk.Submission(
                    definition,null,null,"Borrow camera",null,"rollback-submit",null,booking),(r,s,d,c,o,a)->reviewer);
            request=submitted.id();
            task=desk.inbox(tenant,reviewer,false).getFirst().id();
            db.commit();
        }
        // The trigger belongs only to the disposable test schema. Other sessions do not set this flag.
        try(var owner=connect("campusos_migrator","CAMPUSOS_MIGRATION_PASSWORD"); var ddl=owner.createStatement()) {
            ddl.execute("""
                    create function fail_booking_event() returns trigger language plpgsql as $$
                    begin
                       if current_setting('campusos.test_failure',true)='on' then raise exception 'injected outbox failure'; end if;
                       return new;
                    end; $$;
                    create trigger fail_booking_event before insert on outbox_events for each row execute function fail_booking_event()
                    """);
            owner.commit();
        }
        try(var db=runtime()) {
            context(db,tenant);
            value(db,"select set_config('campusos.test_failure','on',true)");
            var edit=new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L,"APPROVE",null,"rollback-decision");
            assertThrows(org.springframework.dao.DataAccessException.class,
                    ()->workflow(db).decide(tenant,reviewer,task,edit,(r,s,d,c,o,a)->reviewer));
            db.rollback();
            context(db,tenant);
            assertThat(value(db,"select state from requests where id=?",request)).isEqualTo("IN_REVIEW");
            assertThat(value(db,"select count(*) from decisions where task_id=?",task)).isEqualTo("0");
            assertThat(value(db,"select count(*) from allocations where reservation_id=(select id from reservations where request_id=?)",request)).isEqualTo("0");
            assertThat(value(db,"select count(*) from audit_events where target_id=(select id from reservations where request_id=?)",request)).isEqualTo("0");
            assertThat(workflow(db).decide(tenant,reviewer,task,edit,(r,s,d,c,o,a)->reviewer).state()).isEqualTo("CONFIRMED");
            db.commit();
        }
    }

    @Test
    void allocationBoundariesReleaseAndClosures() throws SQLException {
        try (var db = runtime()) {
            context(db, alderInstitution);
            Lab lab = lab(db);
            for (var invalid : new String[]{"empty", "(2027-01-05,2027-01-06]", "[2027-01-05,)", "[2027-01-05,infinity)"}) {
                var point = db.setSavepoint();
                assertThat(assertThrows(SQLException.class, () -> lab.reservation(db, invalid)).getSQLState()).isEqualTo("23514");
                db.rollback(point);
            }
            expectFailure(db, "42501", "update workflow_versions set number=2 where id=? returning id", lab.workflow());
            UUID first = lab.reservation(db, SLOT);
            UUID second = lab.reservation(db, SLOT);
            UUID allocation = id(db, ALLOCATE, alderInstitution, lab.resource(), first, SLOT);
            expectFailure(db, "23P01", ALLOCATE, alderInstitution, lab.resource(), second, SLOT);
            String adjacent = "[2027-01-05 11:00Z,2027-01-05 12:00Z)";
            id(db, ALLOCATE, alderInstitution, lab.resource(), lab.reservation(db, adjacent), adjacent);
            value(db, "update allocations set active=false where id=? returning id", allocation);
            id(db, ALLOCATE, alderInstitution, lab.resource(), second, SLOT);
            id(db, "insert into resource_closures(tenant_id,resource_id,slot,reason) values (?,?,'[2027-01-05 10:30Z,)','Repair') returning id",
                    alderInstitution, lab.resource());
            assertThat(value(db, "select count(*) from allocations where resource_id=? and active", lab.resource())).isEqualTo("2");
            String after = "[2027-01-05 12:00Z,2027-01-05 13:00Z)";
            expectFailure(db, "23P01", ALLOCATE, alderInstitution, lab.resource(), lab.reservation(db, after), after);
            expectFailure(db, "23503", ALLOCATE, alderInstitution, lab.resource(), first, "[2027-01-04 10:00Z,2027-01-04 11:00Z)");
            db.rollback();
        }
    }

    @Test
    void uncommittedOutageSerializesAllocationAndCommitClosesSlot() throws SQLException {
        try (var closure = runtime(); var booking = runtime()) {
            context(closure, alderInstitution);
            Lab lab = lab(closure);
            UUID reservation = lab.reservation(closure, SLOT);
            closure.commit();
            context(closure, alderInstitution);
            id(closure, "insert into resource_closures(tenant_id,resource_id,slot,reason) values (?,?,?::tstzrange,'Outage') returning id",
                    alderInstitution, lab.resource(), SLOT);
            context(booking, alderInstitution);
            value(booking, "select set_config('lock_timeout','300ms',true)");
            expectFailure(booking, "55P03", ALLOCATE, alderInstitution, lab.resource(), reservation, SLOT);
            closure.commit();
            expectFailure(booking, "23P01", ALLOCATE, alderInstitution, lab.resource(), reservation, SLOT);
        }
    }

    @Test
    void oneHundredCompetingReservationsProduceOneActiveAllocation() throws Exception {
        Lab lab;
        var contenders = new ArrayList<UUID>();
        try (var db = runtime()) {
            context(db, alderInstitution);
            lab = lab(db);
            for (int i = 0; i < 100; i++) {
                contenders.add(lab.reservation(db, SLOT));
            }
            db.commit();
        }
        // Keep the test below the local PostgreSQL connection budget.
        int workers = 16;
        var ready = new CountDownLatch(workers);
        var start = new CountDownLatch(1);
        var outcomes = new ArrayList<Future<String>>();
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (UUID contender : contenders) {
                outcomes.add(pool.submit(() -> {
                    try (var db = runtime()) {
                        context(db, alderInstitution);
                        ready.countDown();
                        if (!start.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("Start barrier timed out");
                        try {
                            id(db, ALLOCATE, alderInstitution, lab.resource(), contender, SLOT);
                            db.commit();
                            return "confirmed";
                        } catch (SQLException failure) {
                            db.rollback();
                            if (!"23P01".equals(failure.getSQLState())) throw failure;
                            return "conflict";
                        }
                    }
                }));
            }
            try {
                assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            } finally {
                start.countDown();
            }
            int confirmed = 0;
            for (var outcome : outcomes) {
                if (outcome.get(30, TimeUnit.SECONDS).equals("confirmed")) confirmed++;
            }
            assertThat(confirmed).isOne();
        }
        try (var db = runtime()) {
            context(db, alderInstitution);
            assertThat(value(db, "select count(*) from allocations where resource_id=? and active", lab.resource())).isEqualTo("1");
        }
    }

    @Test
    void maintenanceLifecycleReopenOutageAndRestoredBooking() throws Exception {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        UUID tenant = alderInstitution;
        UUID reporter, techNorth, techWest, campusNorth, campusWest, dept, lab, resource;
        try (var admin = connect("postgres", "POSTGRES_PASSWORD")) {
            var members = new ArrayList<UUID>();
            for (int i = 0; i < 3; i++) {
                var user = id(admin, "insert into users(issuer,subject) values ('maint-test',?) returning id", UUID.randomUUID().toString());
                members.add(id(admin, "insert into memberships(tenant_id,user_id,status,display_name) values (?,?,'ACTIVE',?) returning id",
                        tenant, user, "Member " + i));
            }
            reporter = members.get(0);
            techNorth = members.get(1);
            techWest = members.get(2);
            campusNorth = id(admin, "insert into campuses(tenant_id,name,iana_zone) values (?,'North Maint','UTC') returning id", tenant);
            campusWest = id(admin, "insert into campuses(tenant_id,name,iana_zone) values (?,'West Maint','UTC') returning id", tenant);
            dept = id(admin, "insert into departments(tenant_id,campus_id,name) values (?,?,'Physics') returning id", tenant, campusNorth);
            lab = id(admin, "insert into laboratories(tenant_id,department_id,name) values (?,?,'Optics Lab') returning id", tenant, dept);
            admin.commit();
        }
        try (var db = runtime()) {
            context(db, tenant);
            var wf = workflow(db);
            var res = reservations(db);
            var maint = maintenance(db);
            var roles = scopedRoles(db);
            UUID def = wf.create(tenant, "Maintenance Booking WF", null);
            wf.publishGraph(tenant, reporter, def, 0, json.readTree(org.campusos.workflow.ApprovalGraph.DEFAULT.replace("DEPARTMENT", "INSTITUTION")));
            resource = res.create(tenant, reporter, new org.campusos.reservation.ReservationDesk.ResourceEdit(
                    campusNorth, dept, lab, "Laser Bench", "LAB", 4,
                    new org.campusos.reservation.ReservationDesk.Rules(def, 0, 24, 180, 0, 30)));
            var jdbc = org.springframework.jdbc.core.simple.JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(db, true));
            jdbc.sql("""
                    insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,valid_from)
                    select ?,?,id,code,?,now() from roles where code='TECHNICIAN'
                    """).params(tenant, techWest, campusWest).update();
            jdbc.sql("""
                    insert into role_grants(tenant_id,membership_id,role_id,role_code,laboratory_id,valid_from)
                    select ?,?,id,code,?,now() from roles where code='TECHNICIAN'
                    """).params(tenant, techNorth, lab).update();

            assertThat(roles.isTechnician(tenant, campusNorth, lab, techNorth)).isTrue();
            assertThat(roles.isTechnician(tenant, campusNorth, lab, techWest)).isFalse();
            assertThat(roles.technicians(tenant, campusNorth, lab)).extracting(org.campusos.authorization.ScopedRoles.Technician::id)
                    .containsExactly(techNorth);

            // Keep all three hourly slots inside one campus day even when verification runs near midnight.
            var zone = java.time.ZoneId.of(value(db, "select iana_zone from campuses where id=?", campusNorth));
            var start = java.time.LocalDate.now(zone).plusDays(1).atTime(9,0).atZone(zone).toOffsetDateTime();
            var slot = new org.campusos.reservation.ReservationDesk.Slot(resource, start, start.plusHours(1));
            var existingBooking = wf.submit(tenant, reporter, new org.campusos.workflow.WorkflowDesk.Submission(
                    def, null, null, "Existing booking", null, "maint-b1", 0L, slot), (r, s, d, c, req, cand) -> techNorth);
            assertThat(existingBooking.state()).isEqualTo("IN_REVIEW");
            var existingTask = wf.inbox(tenant, techNorth, false).getFirst();
            assertThat(wf.decide(tenant, techNorth, existingTask.id(),
                    new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L, "APPROVE", null, "maint-d1"),
                    (r, s, d, c, req, cand) -> techNorth).state()).isEqualTo("CONFIRMED");

            var ticket = maint.create(tenant, reporter, new org.campusos.maintenance.MaintenanceDesk.TicketCreate(
                    null, resource, null, "EQUIPMENT", "Laser alignment fault", "HIGH", "HIGH", "Beam drifted 3mm"));
            var secondTicket = maint.create(tenant, reporter, new org.campusos.maintenance.MaintenanceDesk.TicketCreate(
                    campusNorth, null, "Corridor B", "LIGHTING", "Emergency light flickering", "LOW", "LOW", null));
            assertThat(ticket.state()).isEqualTo("OPEN");
            assertThat(ticket.slaStatus()).isEqualTo("UNSET");

            var lock = maint.lock(tenant, ticket.id());
            ticket = maint.transition(tenant, reporter, lock, new org.campusos.maintenance.MaintenanceDesk.TicketTransition(
                    0L, "TRIAGE", "HIGH", "CRITICAL", null, null, "Triaged for lab optics"));
            assertThat(ticket.state()).isEqualTo("TRIAGED");
            assertThat(ticket.dueAt()).isNotNull();
            assertThat(ticket.slaStatus()).isEqualTo("ON_TRACK");

            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(1L, "ESCALATE", null, null, null, null, "Class scheduled"));
            assertThat(ticket.priority()).isEqualTo("URGENT");
            assertThat(ticket.escalatedAt()).isNotNull();

            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(2L, "ASSIGN", null, null, null, techNorth, "Assigned lab tech"));
            assertThat(ticket.state()).isEqualTo("ASSIGNED");

            ticket = maint.transition(tenant, techNorth, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(3L, "START", null, null, null, null, "Inspecting bench"));
            assertThat(ticket.state()).isEqualTo("IN_PROGRESS");

            UUID closureId = res.openOutage(tenant, reporter, resource, ticket.id(), null, null, "Safety interlock repair");
            ticket = maint.recordClosureActivity(tenant, reporter, maint.lock(tenant, ticket.id()),
                    "TICKET_OUTAGE_ACTIVATED", "Outage activated: Safety interlock repair", closureId);
            assertThat(ticket.closures()).hasSize(1);
            assertThat(ticket.closures().getFirst().active()).isTrue();
            assertThat(res.hasActiveTicketOutage(tenant, ticket.id())).isTrue();
            assertThat(res.bookings(tenant, reporter, false)).anyMatch(b -> b.affected() && "CONFIRMED".equals(b.state()));
            assertThat(value(db, "select count(*) from outbox_events where tenant_id=? and event_type='RESERVATION_OUTAGE_IMPACT'", tenant)).isEqualTo("1");

            // A new booking during the ongoing outage must conflict, while existing confirmed booking stays preserved.
            var blocked = wf.submit(tenant, reporter, new org.campusos.workflow.WorkflowDesk.Submission(
                    def, null, null, "Blocked during outage", null, "maint-b2", 0L,
                    new org.campusos.reservation.ReservationDesk.Slot(resource, start.plusHours(2), start.plusHours(3))),
                    (r, s, d, c, req, cand) -> techNorth);
            var blockedTask = wf.inbox(tenant, techNorth, false).getFirst();
            assertThat(wf.decide(tenant, techNorth, blockedTask.id(),
                    new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L, "APPROVE", null, "maint-d2"),
                    (r, s, d, c, req, cand) -> techNorth).state()).isEqualTo("ALLOCATION_CONFLICT");

            ticket = maint.transition(tenant, techNorth, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(5L, "RESOLVE", null, null, null, null, "Recalibrated mirror mount"));
            assertThat(ticket.state()).isEqualTo("RESOLVED");
            assertThat(ticket.slaStatus()).isEqualTo("MET");

            // Reopen preserves all prior events and clears active assignment until re-triaged.
            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(6L, "REOPEN", null, null, null, null, "Drift recurred under load"));
            assertThat(ticket.state()).isEqualTo("REOPENED");
            assertThat(ticket.events()).hasSize(8);
            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(7L, "TRIAGE", "URGENT", "CRITICAL", null, null, "Re-triaged"));
            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(8L, "ASSIGN", null, null, null, techNorth, "Reassigned"));
            ticket = maint.transition(tenant, techNorth, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(9L, "START", null, null, null, null, "Replacing mount"));
            ticket = maint.transition(tenant, techNorth, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(10L, "RESOLVE", null, null, null, null, "Replaced mount"));

            // Restore availability and close ticket. Verify a second ticket outage does not interfere when independent.
            assertThat(res.restoreTicketOutages(tenant, reporter, ticket.id())).isEqualTo(1);
            ticket = maint.recordClosureActivity(tenant, reporter, maint.lock(tenant, ticket.id()),
                    "TICKET_OUTAGE_RESTORED", "Availability restored", resource);
            assertThat(res.hasActiveTicketOutage(tenant, ticket.id())).isFalse();
            assertThat(ticket.closures().getFirst().active()).isFalse();
            assertThat(res.bookings(tenant, reporter, false)).noneMatch(org.campusos.reservation.ReservationDesk.Booking::affected);
            ticket = maint.transition(tenant, reporter, maint.lock(tenant, ticket.id()),
                    new org.campusos.maintenance.MaintenanceDesk.TicketTransition(12L, "CLOSE", null, null, null, null, "Verified clean"));
            assertThat(ticket.state()).isEqualTo("CLOSED");
            assertThat(ticket.events()).hasSize(14);

            // Booking after restoration succeeds.
            var restoredSlot = new org.campusos.reservation.ReservationDesk.Slot(resource, start.plusHours(4), start.plusHours(5));
            var afterRestore = wf.submit(tenant, reporter, new org.campusos.workflow.WorkflowDesk.Submission(
                    def, null, null, "After restore", null, "maint-b3", 0L, restoredSlot),
                    (r, s, d, c, req, cand) -> techNorth);
            var afterTask = wf.inbox(tenant, techNorth, false).getFirst();
            assertThat(wf.decide(tenant, techNorth, afterTask.id(),
                    new org.campusos.workflow.WorkflowDesk.DecisionEdit(0L, "APPROVE", null, "maint-d3"),
                    (r, s, d, c, req, cand) -> techNorth).state()).isEqualTo("CONFIRMED");

            // Check SLA breach on an overdue open ticket.
            jdbc.sql("update maintenance_tickets set due_at=now()-interval '1 hour' where tenant_id=? and id=?")
                    .params(tenant, secondTicket.id()).update();
            assertThat(maint.get(tenant, reporter, secondTicket.id()).slaStatus()).isEqualTo("BREACHED");
            db.commit();
        }
    }
}
