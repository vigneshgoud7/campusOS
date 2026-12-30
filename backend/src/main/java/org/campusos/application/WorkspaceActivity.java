package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class WorkspaceActivity {
    private final JdbcClient db;

    WorkspaceActivity(JdbcClient db) {
        this.db = db;
    }

    record Profile(String displayName, String theme, List<String> roles, List<String> views,
                   UUID memberId, List<UUID> resourceCreationCampuses) {}
    record Preferences(String theme) {}
    record Notice(UUID id, String summary, boolean read, long sequence) {}
    record Inbox(List<Notice> items, long unread) {}
    @Schema(name = "WorkspaceEvent")
    record Event(UUID id, String action, String targetKind, UUID targetId, String label, String actorName,
                 OffsetDateTime occurredAt) {}

    Profile profile(WorkspaceAccess actor) {
        var row = db.sql("select display_name, workspace_theme from memberships where tenant_id=? and id=?")
                .params(actor.tenant(), actor.member()).query().singleRow();
        var views = new java.util.ArrayList<>(List.of("overview", "calendar", "requests",
                "maintenance", "resources", "notifications", "settings", "graph-workflows", "resource-policies", "maintenance-outages"));
        if (actor.has("FACULTY", "HOD", "CAMPUS_ADMIN", "RESOURCE_MANAGER", "INSTITUTION_ADMIN")) views.add("approvals");
        if (actor.institutionAdmin()) views.add("workflows");
        if (actor.has("STUDENT","FACULTY","HOD")) views.add("subjects");
        if (actor.has("STUDENT","FACULTY","HOD","CAMPUS_ADMIN","INSTITUTION_ADMIN")) views.add("timetable");
        if (actor.fullAudit() || !actor.auditCampuses().isEmpty()) {
            views.add("analytics");
            views.add("audit");
        }
        if (actor.institutionAdmin() || actor.has("CAMPUS_ADMIN")) views.add("administration");
        List<UUID> creation = actor.has("INSTITUTION_ADMIN","CAMPUS_ADMIN","RESOURCE_MANAGER")
                ? db.sql("select id from campuses where tenant_id=?").param(actor.tenant()).query(UUID.class).list()
                    .stream().filter(id -> actor.managesResource(id,null,null)).toList()
                : List.of();
        return new Profile((String) row.get("display_name"), (String) row.get("workspace_theme"),
                actor.grants().stream().map(WorkspaceAccess.Grant::roleCode).distinct().sorted().toList(), views, actor.member(), creation);
    }

    Profile settings(WorkspaceAccess actor, Preferences edit) {
        if (edit.theme() == null || !Set.of("SYSTEM", "LIGHT", "DARK").contains(edit.theme())) {
            throw invalid("Choose system, light or dark appearance.");
        }
        db.sql("update memberships set workspace_theme=? where tenant_id=? and id=?")
                .params(edit.theme(), actor.tenant(), actor.member()).update();
        return profile(actor);
    }

    Inbox inbox(WorkspaceAccess actor) {
        var items = db.sql("""
                select id,summary,read_at is not null as read,sequence from notifications
                where tenant_id=? and recipient_id=? order by sequence desc limit 100
                """).params(actor.tenant(), actor.member()).query(Notice.class).list();
        long unread = db.sql("select count(*) from notifications where tenant_id=? and recipient_id=? and read_at is null")
                .params(actor.tenant(), actor.member()).query(Long.class).single();
        return new Inbox(items, unread);
    }

    Inbox read(WorkspaceAccess actor, UUID id) {
        var sql = db.sql("""
                update notifications set read_at=coalesce(read_at,now()) where tenant_id=? and recipient_id=?
                """ + (id == null ? " and read_at is null" : " and id=?"));
        int count = (id == null ? sql.params(actor.tenant(), actor.member())
                : sql.params(actor.tenant(), actor.member(), id)).update();
        if (id != null && count == 0) throw notFound();
        return inbox(actor);
    }

    void notify(WorkspaceAccess actor, UUID recipient, String summary) {
        db.sql("select id from memberships where tenant_id=? and id=? for no key update")
                .params(actor.tenant(), recipient).query(UUID.class).single();
        db.sql("""
                insert into notifications(tenant_id,recipient_id,event_id,sequence,summary)
                select ?,?,gen_random_uuid(),coalesce(max(sequence),0)+1,? from notifications where tenant_id=? and recipient_id=?
                """).params(actor.tenant(), recipient, summary, actor.tenant(), recipient).update();
    }

    void audit(WorkspaceAccess actor, String action, String targetKind, UUID target, UUID campus, String label) {
        db.sql("""
                insert into audit_events(tenant_id,actor_id,action,target_kind,target_id,trace_id,changes,occurred_at)
                values (?,?,?,?,?,gen_random_uuid()::text,jsonb_build_object('label',?::text,'campusId',?::uuid),clock_timestamp())
                """).params(actor.tenant(), actor.member(), action, targetKind, target, label, campus).update();
    }

    private static final String EVENTS = """
            select a.id,a.action,a.target_kind,a.target_id,coalesce(a.changes->>'label',a.changes->>'name',a.target_kind) as label,
                   m.display_name as actor_name,a.occurred_at from audit_events a
            left join memberships m on (m.tenant_id,m.id)=(a.tenant_id,a.actor_id)
            where a.tenant_id=:tenant
            """;

    List<Event> events(WorkspaceAccess actor, String query) {
        if (!actor.fullAudit() && actor.auditCampuses().isEmpty()) throw forbidden();
        String scope = actor.fullAudit() ? "" : """
                 and (a.changes->>'campusId' in (:campuses)
                      or exists(select from organization_units u where u.tenant_id=a.tenant_id
                          and u.id=a.target_id and u.kind=a.target_kind and u.campus_id::text in (:campuses)))
                """;
        var sql = db.sql(EVENTS + scope + """
                 and strpos(lower(concat(a.action,' ',a.target_kind,' ',a.changes->>'label',' ',m.display_name)),lower(:query))>0
                 order by a.occurred_at desc,a.id desc limit 150
                """).param("tenant", actor.tenant()).param("query", query);
        if (!actor.fullAudit()) sql = sql.param("campuses", actor.auditCampuses().stream().map(UUID::toString).toList());
        return sql.query(Event.class).list();
    }

    List<Event> timeline(WorkspaceAccess actor, UUID request) {
        return db.sql(EVENTS + """
                 and a.target_kind='REQUEST' and a.target_id=:request
                 order by a.occurred_at,a.id
                """).param("tenant", actor.tenant()).param("request", request).query(Event.class).list();
    }
}
