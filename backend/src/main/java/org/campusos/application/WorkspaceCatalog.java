package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class WorkspaceCatalog {
    private static final Set<String> TYPES = Set.of("LAB", "ROOM", "HALL", "EQUIPMENT", "SPORTS");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE", "RETIRED");
    private static final String RESOURCE_ROWS = """
            select r.*,c.name as campus_name,
                   (policy.rules->>'workspaceWorkflowId')::uuid as default_route,
                   (policy.rules->>'facultyWorkflowId')::uuid as faculty_route,
                   (policy.rules->>'hodWorkflowId')::uuid as hod_route,
                   (policy.rules->>'adminWorkflowId')::uuid as admin_route
            from resources r
            left join lateral (select p.rules from resource_policies p
                where (p.tenant_id,p.resource_id)=(r.tenant_id,r.id) and p.effective_at<=now()
                order by p.revision desc limit 1) policy on true
            join campuses c on (c.tenant_id,c.id)=(r.tenant_id,r.campus_id) where r.tenant_id=?
            """;
    private final JdbcClient db;
    private final WorkspaceActivity activity;

    WorkspaceCatalog(JdbcClient db, WorkspaceActivity activity) {
        this.db = db;
        this.activity = activity;
    }

    @Schema(name = "WorkspaceResource")
    record Resource(UUID id, String name, String type, String campusName, UUID campusId, UUID departmentId,
                    UUID laboratoryId, long capacity, String status, long version, boolean editable, UUID workspaceWorkflowId) {}
    @Schema(name = "WorkspaceResourceEdit")
    record ResourceEdit(String name, String type, UUID campusId, long capacity, String status, Long version) {}
    record ResourceScope(UUID id, UUID campusId, UUID departmentId, UUID laboratoryId, String status, long version) {
        UUID route(WorkspaceAccess actor, UUID fallback, UUID faculty, UUID hod, UUID admin) {
            if (admin != null && actor.can("CAMPUS_ADMIN", campusId, null, null)) return admin;
            if (hod != null && actor.can("HOD", campusId, departmentId, laboratoryId)) return hod;
            if (faculty != null && actor.can("FACULTY", campusId, departmentId, laboratoryId)) return faculty;
            return fallback;
        }

        boolean editable(WorkspaceAccess actor) {
            return actor.managesResource(campusId, departmentId, laboratoryId);
        }
    }

    ResourceScope resource(WorkspaceAccess actor, UUID id) {
        return db.sql("""
                select id,campus_id,department_id,laboratory_id,status,version from resources
                where tenant_id=? and id=?
                """).params(actor.tenant(), id).query(ResourceScope.class).optional().orElseThrow(WorkspaceAccess::notFound);
    }

    List<Resource> list(WorkspaceAccess actor, String query) {
        return db.sql(RESOURCE_ROWS + """
                and (strpos(lower(r.name),lower(?))>0 or strpos(lower(c.name),lower(?))>0)
                order by r.name,r.id
                """).params(actor.tenant(), query, query).query((rs, row) -> readResource(actor,rs)).list().stream()
                .filter(this::visible).limit(150).toList();
    }

    Resource detail(WorkspaceAccess actor, UUID id) {
        return db.sql(RESOURCE_ROWS + " and r.id=?").params(actor.tenant(),id).query((rs,row) -> readResource(actor,rs))
                .optional().filter(this::visible).orElseThrow(WorkspaceAccess::notFound);
    }

    private Resource readResource(WorkspaceAccess actor, ResultSet rs) throws SQLException {
        var item = new ResourceScope(rs.getObject("id", UUID.class), rs.getObject("campus_id", UUID.class),
                rs.getObject("department_id", UUID.class), rs.getObject("laboratory_id", UUID.class),
                rs.getString("status"), rs.getLong("version"));
        return new Resource(item.id(), rs.getString("name"), rs.getString("type"), rs.getString("campus_name"),
                item.campusId(), item.departmentId(), item.laboratoryId(), rs.getLong("capacity"), item.status(),
                item.version(), item.editable(actor), item.route(actor, rs.getObject("default_route", UUID.class),
                        rs.getObject("faculty_route", UUID.class), rs.getObject("hod_route", UUID.class),
                        rs.getObject("admin_route", UUID.class)));
    }

    private boolean visible(Resource item) {
        return item.status().equals("ACTIVE") || item.editable();
    }

    UUID save(WorkspaceAccess actor, UUID id, ResourceEdit edit) {
        String name = required(edit.name(), 160, "Resource name");
        if (edit.type() == null || !TYPES.contains(edit.type()) || edit.status() == null || !STATUSES.contains(edit.status())
                || edit.campusId() == null || edit.capacity() < 1 || edit.capacity() > 100_000) {
            throw invalid("Choose a valid type, campus, capacity and status.");
        }
        if (id == null) {
            if (!actor.managesResource(edit.campusId(), null, null)) throw forbidden();
            var campus = db.sql("select id from campuses where tenant_id=? and id=?")
                    .params(actor.tenant(), edit.campusId()).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
            id = db.sql("""
                    insert into resources(tenant_id,campus_id,type,name,capacity,status) values (?,?,?,?,?,?) returning id
                    """).params(actor.tenant(), campus, edit.type(), name, edit.capacity(), edit.status()).query(UUID.class).single();
            db.sql("""
                    insert into resource_policies(tenant_id,resource_id,revision,rules,effective_at)
                    values (?,?,1,'{}'::jsonb,now())
                    """).params(actor.tenant(), id).update();
            activity.audit(actor, "RESOURCE_CREATED", "RESOURCE", id, campus, name);
        } else {
            var previous = resource(actor, id);
            if (!previous.editable(actor)) throw forbidden();
            if (!previous.campusId().equals(edit.campusId())) throw invalid("An existing resource keeps its campus.");
            int changed = db.sql("""
                    update resources set name=?,type=?,capacity=?,status=?,version=version+1
                    where tenant_id=? and id=? and version=?
                    """).params(name, edit.type(), edit.capacity(), edit.status(), actor.tenant(), id, edit.version()).update();
            if (changed != 1) throw conflict("The resource changed. Refresh and edit its latest version.");
            activity.audit(actor, "RESOURCE_UPDATED", "RESOURCE", id, edit.campusId(), name);
        }
        return id;
    }

    record CalendarEntry(UUID id, UUID resourceId, String resourceName, OffsetDateTime startAt, OffsetDateTime endAt, String state) {}

    List<CalendarEntry> calendar(WorkspaceAccess actor, OffsetDateTime from, OffsetDateTime to, UUID resourceId) {
        if (from == null || to == null || !to.isAfter(from) || ChronoUnit.DAYS.between(from, to) > 32) {
            throw invalid("Choose a calendar window of up to 32 days.");
        }
        if (resourceId != null) {
            var resource = resource(actor, resourceId);
            if (!resource.status().equals("ACTIVE") && !resource.editable(actor)) throw notFound();
        }
        return db.sql("""
                select events.* from (
                    select a.id,r.id as resource_id,r.name as resource_name,lower(a.slot) as start_at,
                           upper(a.slot) as end_at,'CONFIRMED' as state
                    from allocations a join resources r on (r.tenant_id,r.id)=(a.tenant_id,a.resource_id)
                    join reservations b on (b.tenant_id,b.id)=(a.tenant_id,a.reservation_id)
                    where a.tenant_id=:tenant and a.active and r.status='ACTIVE'
                      and b.state in ('CONFIRMED','CHECKED_IN','CHECKED_OUT','COMPLETED')
                      and a.slot && tstzrange(:fromAt,:toAt,'[)')
                    union all
                    select c.id,r.id,r.name,lower(c.slot),upper(c.slot),
                           case when exists(select from teaching_sessions t where t.tenant_id=c.tenant_id and t.closure_id=c.id)
                                then 'SCHEDULED' else 'CLOSED' end
                    from resource_closures c join resources r on (r.tenant_id,r.id)=(c.tenant_id,c.resource_id)
                    where c.tenant_id=:tenant and r.status='ACTIVE' and c.restored_at is null
                      and c.slot && tstzrange(:fromAt,:toAt,'[)')
                ) events where (:resource::uuid is null or resource_id=:resource::uuid) order by start_at,id limit 1000
                """).param("tenant", actor.tenant()).param("fromAt", from).param("toAt", to).param("resource", resourceId)
                .query(CalendarEntry.class).list();
    }
}
