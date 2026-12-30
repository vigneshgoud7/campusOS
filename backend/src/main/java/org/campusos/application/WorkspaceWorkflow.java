package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.campusos.authorization.ScopedRoles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class WorkspaceWorkflow {
    private static final Set<String> REVIEW_ROLES = Set.of("FACULTY", "HOD", "CAMPUS_ADMIN", "RESOURCE_MANAGER", "INSTITUTION_ADMIN");
    private static final Set<String> SCOPES = Set.of("INSTITUTION", "CAMPUS", "DEPARTMENT", "LABORATORY");
    private static final String LATEST_SNAPSHOT = """
            join lateral (select id,snapshot,submitted_at from request_revisions p
                where (p.tenant_id,p.request_id)=(r.tenant_id,r.id) order by p.number desc limit 1) p on true
            """;
    private final JdbcClient db;
    private final ObjectMapper json;
    private final ScopedRoles roles;
    private final WorkspaceCatalog catalog;
    private final WorkspaceActivity activity;
    WorkspaceWorkflow(JdbcClient db, ObjectMapper json, ScopedRoles roles, WorkspaceCatalog catalog,
                      WorkspaceActivity activity) {
        this.db = db;
        this.json = json;
        this.roles = roles;
        this.catalog = catalog;
        this.activity = activity;
    }

    record Stage(String label, String role, String scope) {}
    record Graph(List<Stage> stages) {}
    @Schema(name = "WorkspaceDefinition")
    record Definition(UUID id, String name, UUID departmentId, long version, Long published, List<Stage> stages) {}
    record WorkflowEdit(String name, UUID departmentId, Long version, List<Stage> stages) {}
    record Publish(long version) {}
    record Template(UUID id, String name, UUID departmentId, long number, boolean bookingOnly, List<String> reviewSteps) {}
    @Schema(name = "WorkspaceSubmission")
    record Submission(UUID workflowId, String title, String purpose, UUID resourceId, OffsetDateTime startAt,
                      OffsetDateTime endAt,
                      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                      BookingDetails booking) {}
    enum BookingKind { CLASS, PRACTICAL, EXAM, EVENT }
    record BookingDetails(BookingKind kind, String course, UUID sectionId, Integer attendees) {}
    record SectionOption(UUID id, String label) {}
    record Snapshot(String title, String purpose, BookingDetails booking, String sectionLabel) {}
    record Clarification(String purpose) {}
    record Outcome(UUID id, String state) {}
    record RequestItem(UUID id, String title, String workflowName, long workflowVersion, String state, OffsetDateTime submittedAt,
                       String resourceName, OffsetDateTime startAt, OffsetDateTime endAt, boolean cancellable) {}
    record RequestDetail(RequestItem request, String purpose, List<WorkspaceActivity.Event> timeline,
                         BookingDetails booking, String sectionLabel) {}
    record Task(UUID id, UUID requestId, String title, String purpose, String stage, String resourceName,
                String requesterName, OffsetDateTime startAt, OffsetDateTime endAt, long version, OffsetDateTime dueAt,
                String bookingKind, String course, String sectionLabel, Integer attendees, Long capacity) {}
    record Decision(long version, String outcome, String reason) {}
    private record Publication(UUID id, UUID departmentId, String graph, boolean bookingOnly) {}
    private static final String BOOKING_ONLY = """
            exists (select from resource_policies p where p.tenant_id=d.tenant_id
                and p.rules->>'bookingOnly'='true' and d.id::text in (p.rules->>'workspaceWorkflowId',p.rules->>'facultyWorkflowId',p.rules->>'hodWorkflowId'))
            as booking_only
            """;
    private record Execution(UUID id, UUID requesterId, UUID workflowVersionId, String state, UUID instanceId,
                             UUID revisionId, String title, UUID reservationId, UUID resourceId, UUID departmentId,
                             String graph, UUID assigneeId, UUID executionId, long taskVersion, String taskState, int stage) {}

    private void requireDesigner(WorkspaceAccess actor) {
        if (!actor.institutionAdmin()) throw forbidden();
    }

    private List<Stage> stages(String content) {
        return json.readValue(content, Graph.class).stages();
    }

    List<Definition> definitions(WorkspaceAccess actor) {
        requireDesigner(actor);
        return db.sql("""
                select d.id,d.name,d.department_id,d.version,d.draft_graph::text,
                (select max(v.number) from workflow_versions v where (v.tenant_id,v.definition_id)=(d.tenant_id,d.id)) published
                from workflow_definitions d where d.tenant_id=? and jsonb_exists(d.draft_graph,'stages') order by d.name,d.id limit 100
                """).param(actor.tenant()).query((rs, row) -> new Definition(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getObject("department_id", UUID.class), rs.getLong("version"), rs.getObject("published", Long.class),
                stages(rs.getString("draft_graph")))).list();
    }

    UUID save(WorkspaceAccess actor, UUID id, WorkflowEdit edit) {
        requireDesigner(actor);
        String name = required(edit.name(), 160, "Workflow name");
        if (edit.departmentId() != null) departmentCampus(actor, edit.departmentId());
        if (edit.stages() == null || edit.stages().isEmpty() || edit.stages().size() > 12) throw invalid("Add 1 to 12 review stages.");
        for (var stage : edit.stages()) {
            if (stage == null || stage.role() == null || !REVIEW_ROLES.contains(stage.role())
                    || stage.scope() == null || !SCOPES.contains(stage.scope())) {
                throw invalid("Each stage needs a review role and scope.");
            }
            required(stage.label(), 100, "Stage label");
            if ((stage.role().equals("HOD") && !stage.scope().equals("DEPARTMENT"))
                    || (stage.role().equals("INSTITUTION_ADMIN") && !stage.scope().equals("INSTITUTION"))
                    || (stage.role().equals("CAMPUS_ADMIN") && !stage.scope().equals("CAMPUS"))
                    || (stage.role().equals("RESOURCE_MANAGER") && stage.scope().equals("INSTITUTION"))
                    || (stage.role().equals("FACULTY") && stage.scope().equals("LABORATORY"))) {
                throw invalid("The review role must support its selected scope.");
            }
        }
        String content = json.writeValueAsString(new Graph(edit.stages()));
        if (id == null) {
            id = db.sql("""
                    insert into workflow_definitions(tenant_id,department_id,name,draft_graph) values (?,?,?,?::jsonb) returning id
                    """).params(actor.tenant(), edit.departmentId(), name, content).query(UUID.class).single();
        } else {
            int changed = db.sql("""
                    update workflow_definitions set department_id=?,name=?,draft_graph=?::jsonb,version=version+1
                    where tenant_id=? and id=? and version=? and department_id is not distinct from ?::uuid
                      and jsonb_exists(draft_graph,'stages')
                    """).params(edit.departmentId(), name, content, actor.tenant(), id, edit.version(), edit.departmentId()).update();
            if (changed != 1) throw conflict("This workflow changed or its department is fixed. Refresh and try again.");
        }
        return id;
    }

    long publish(WorkspaceAccess actor, UUID id, Publish edit) {
        requireDesigner(actor);
        record Draft(String name, long version, String graph, UUID departmentId) {}
        var draft = db.sql("""
                select name,version,draft_graph::text as graph,department_id from workflow_definitions
                where tenant_id=? and id=? and jsonb_exists(draft_graph,'stages') for update
                """).params(actor.tenant(), id).query(Draft.class).optional().orElseThrow(WorkspaceAccess::notFound);
        if (draft.version() != edit.version()) throw conflict("Save or reload the latest draft before publishing.");
        if (stages(draft.graph()) == null || stages(draft.graph()).isEmpty()) throw invalid("Add review stages before publishing.");
        long number = db.sql("""
                insert into workflow_versions(tenant_id,definition_id,number,graph,publisher_id)
                select ?,?,coalesce(max(number),0)+1,?::jsonb,? from workflow_versions where tenant_id=? and definition_id=?
                returning number
                """).params(actor.tenant(), id, draft.graph(), actor.member(), actor.tenant(), id).query(Long.class).single();
        db.sql("update workflow_definitions set version=version+1 where tenant_id=? and id=?").params(actor.tenant(), id).update();
        activity.audit(actor, "WORKFLOW_PUBLISHED", "WORKFLOW", id, departmentCampus(actor, draft.departmentId()),
                draft.name() + " · version " + number);
        return number;
    }

    List<Template> templates(WorkspaceAccess actor) {
        return db.sql("""
                select d.id,d.name,d.department_id,v.number,v.graph::text as graph,
                """ + BOOKING_ONLY + """
                from workflow_definitions d
                join lateral (select number,graph from workflow_versions
                    where tenant_id=d.tenant_id and definition_id=d.id and jsonb_exists(graph,'stages')
                    order by number desc limit 1) v on true
                where d.tenant_id=? order by d.name,d.id limit 100
                """).param(actor.tenant()).query((rs,n) -> new Template(rs.getObject("id",UUID.class),rs.getString("name"),
                        rs.getObject("department_id",UUID.class),rs.getLong("number"),rs.getBoolean("booking_only"),
                        stages(rs.getString("graph")).stream().map(Stage::label).toList())).list();
    }

    private UUID departmentCampus(WorkspaceAccess actor, UUID departmentId) {
        if (departmentId == null) return null;
        return db.sql("select campus_id from departments where tenant_id=? and id=?").params(actor.tenant(), departmentId)
                .query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
    }

    private record Scope(UUID campus, UUID department, UUID laboratory) {
        UUID id(String scope) {
            return switch (scope) {
                case "CAMPUS" -> campus;
                case "DEPARTMENT" -> department;
                case "LABORATORY" -> laboratory;
                default -> null;
            };
        }
    }

    private Scope scope(WorkspaceAccess actor, UUID department, WorkspaceCatalog.ResourceScope resource) {
        if (resource == null) return new Scope(departmentCampus(actor, department), department, null);
        if (department != null && !department.equals(resource.departmentId())) throw invalid("The resource must belong to the workflow department.");
        return new Scope(resource.campusId(), resource.departmentId(), resource.laboratoryId());
    }

    private UUID reviewer(WorkspaceAccess actor, Scope scope, UUID requester, Stage stage) {
        UUID id = scope.id(stage.scope());
        if (id == null && !stage.scope().equals("INSTITUTION")) throw conflict("Review stage requires a matching " + stage.scope().toLowerCase() + " scope.");
        UUID candidate = null;
        if (stage.scope().equals("DEPARTMENT")) {
            if (stage.role().equals("HOD")) {
                candidate = db.sql("""
                        select hod_id from academic_departments where tenant_id=? and department_id=? and hod_id is not null
                        """).params(actor.tenant(),id).query(UUID.class).optional().orElse(null);
            } else if (stage.role().equals("FACULTY")) {
                candidate = db.sql("""
                        select s.advisor_id from academic_enrolments e join academic_units s
                            on (s.tenant_id,s.department_id,s.id)=(e.tenant_id,e.department_id,e.section_id)
                        where e.tenant_id=? and e.department_id=? and e.student_id=? and s.advisor_id is not null
                        """).params(actor.tenant(),id,requester).query(UUID.class).optional().orElse(null);
            }
        }
        var reviewer = roles.reviewer(actor.tenant(), requester, stage.role(), stage.scope(), id, candidate);
        if (reviewer == null) throw conflict("No eligible reviewer for “" + stage.label() + "”. Ask an institution administrator to staff this workflow.");
        return reviewer;
    }

    List<SectionOption> sections(WorkspaceAccess actor, UUID resourceId) {
        var resource = catalog.resource(actor,resourceId);
        UUID dept = resource.departmentId();
        if (dept == null || !"ACTIVE".equals(resource.status())) return List.of();
        boolean staff = actor.managesResource(resource.campusId(),dept,resource.laboratoryId())
                || actor.can("FACULTY",resource.campusId(),dept,resource.laboratoryId())
                || actor.can("HOD",resource.campusId(),dept,resource.laboratoryId());
        if (!staff && !actor.can("STUDENT",resource.campusId(),dept,resource.laboratoryId())) return List.of();
        return db.sql("""
                select s.id, concat(p.name,' / ',b.name,' / ',y.name,' / ',s.name,' · Semester ',y.semester) as label
                from academic_units s
                join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                join academic_units b on (b.tenant_id,b.id)=(y.tenant_id,y.parent_id)
                join academic_units p on (p.tenant_id,p.id)=(b.tenant_id,b.parent_id)
                where s.tenant_id=? and s.department_id=? and s.kind='SECTION'
                  and (? or exists (select from academic_enrolments e where e.tenant_id=s.tenant_id
                    and e.department_id=s.department_id and e.section_id=s.id and e.student_id=?))
                order by label,s.id
                """).params(actor.tenant(),dept,staff,actor.member()).query(SectionOption.class).list();
    }

    private Snapshot snapshot(WorkspaceAccess actor, Submission edit, String title, String purpose) {
        BookingDetails input = edit.booking();
        if (input==null) return new Snapshot(title,purpose,null,null);
        if (input.kind()==null || edit.resourceId()==null) throw invalid("Choose an activity and a venue.");
        var venue = catalog.detail(actor,edit.resourceId());
        if (!Set.of("ROOM","LAB","HALL","SPORTS").contains(venue.type()))
            throw invalid("Choose a venue for this activity.");
        if (input.attendees()==null || input.attendees()<1 || input.attendees()>venue.capacity())
            throw invalid("Expected attendance must be between 1 and " + venue.capacity() + ".");
        String course = input.kind()==BookingKind.EVENT ? null : required(input.course(),120,"Course");
        String section = null;
        if (input.sectionId()!=null) {
            section = sections(actor,venue.id()).stream().filter(s -> s.id().equals(input.sectionId()))
                    .findFirst().orElseThrow(WorkspaceAccess::forbidden).label();
        }
        return new Snapshot(title,purpose,new BookingDetails(input.kind(),course,input.sectionId(),input.attendees()),section);
    }

    Outcome submit(WorkspaceAccess actor, Submission edit, String key) {
        String title = required(edit.title(), 160, "Request title");
        String purpose = required(edit.purpose(), 2000, "Purpose");
        if (edit.workflowId() == null) throw invalid("Choose a published workflow.");
        String requestKey = required(key, 100, "Idempotency key");
        // Keep pre-upgrade keys replayable for submissions without the optional fields.
        String fingerprint = json.writeValueAsString(edit);
        int claim = db.sql("""
                insert into idempotency_records(tenant_id,actor_id,operation,client_key,fingerprint,expires_at)
                values (?,?,'WORKSPACE_SUBMIT',?,?,now()+interval '24 hours') on conflict do nothing
                """).params(actor.tenant(), actor.member(), requestKey, fingerprint).update();
        if (claim == 0) {
            var saved = db.sql("""
                    select fingerprint,result->>'id' as id from idempotency_records
                    where tenant_id=? and actor_id=? and operation='WORKSPACE_SUBMIT' and client_key=?
                    """).params(actor.tenant(), actor.member(), requestKey).query().singleRow();
            if (!fingerprint.equals(saved.get("fingerprint"))) throw conflict("This submission key belongs to another request.");
            UUID existing = UUID.fromString((String) saved.get("id"));
            String state = db.sql("select state from requests where tenant_id=? and id=?")
                    .params(actor.tenant(), existing).query(String.class).single();
            return new Outcome(existing, state);
        }
        var publication = db.sql("""
                select v.id,d.department_id,v.graph::text,
                """ + BOOKING_ONLY + """
                from workflow_versions v join workflow_definitions d
                  on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                where v.tenant_id=? and v.definition_id=? and jsonb_exists(v.graph,'stages')
                order by v.number desc limit 1
                """).params(actor.tenant(), edit.workflowId()).query(Publication.class).optional().orElseThrow(WorkspaceAccess::notFound);
        if (edit.resourceId()!=null) {
            db.sql("select id from resources where tenant_id=? and id=? for update")
                    .params(actor.tenant(),edit.resourceId()).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
        }
        var resource = edit.resourceId() == null ? null : catalog.resource(actor, edit.resourceId());
        if (resource == null && publication.bookingOnly()) throw invalid("Choose a resource for this booking workflow.");
        if (resource == null && (edit.startAt() != null || edit.endAt() != null)) throw invalid("Choose a resource before setting an interval.");
        if (resource != null && (!resource.status().equals("ACTIVE") || edit.startAt() == null || edit.endAt() == null
                || edit.startAt().isBefore(OffsetDateTime.now()) || !edit.endAt().isAfter(edit.startAt())
                || edit.endAt().isAfter(edit.startAt().plusDays(1)))) throw invalid("Choose a future interval of up to 24 hours for an active resource.");
        var scope = scope(actor, publication.departmentId(), resource);
        if (scope.department()!=null && db.sql("""
                select exists(select from academic_departments where tenant_id=? and department_id=? and not active)
                """).params(actor.tenant(),scope.department()).query(Boolean.class).single()) {
            throw conflict("This department is closed to new requests.");
        }
        var snapshot = snapshot(actor,edit,title,purpose);
        var stages = stages(publication.graph());
        if (stages == null || stages.isEmpty()) throw conflict("This workflow has no configured review stages.");
        UUID request = db.sql("""
                insert into requests(tenant_id,requester_id,workflow_version_id,state) values (?,?,?,'IN_REVIEW') returning id
                """).params(actor.tenant(), actor.member(), publication.id()).query(UUID.class).single();
        UUID revision = db.sql("""
                insert into request_revisions(tenant_id,request_id,number,snapshot) values (?,?,1,?::jsonb) returning id
                """).params(actor.tenant(), request, json.writeValueAsString(snapshot)).query(UUID.class).single();
        UUID instance = db.sql("""
                insert into workflow_instances(tenant_id,request_id,state) values (?,?,'RUNNING') returning id
                """).params(actor.tenant(), request).query(UUID.class).single();
        if (resource != null) {
            record Policy(UUID id, boolean graphWorkflow, UUID defaultRoute, UUID facultyRoute, UUID hodRoute, UUID adminRoute) {}
            var policy = db.sql("""
                    select id,jsonb_exists(rules,'workflowId') as graph_workflow,
                           (rules->>'workspaceWorkflowId')::uuid as default_route,
                           (rules->>'facultyWorkflowId')::uuid as faculty_route,
                           (rules->>'hodWorkflowId')::uuid as hod_route,
                           (rules->>'adminWorkflowId')::uuid as admin_route
                    from resource_policies where tenant_id=? and resource_id=? and effective_at<=clock_timestamp()
                    order by revision desc limit 1
                    """).params(actor.tenant(), resource.id()).query(Policy.class)
                    .optional().orElseThrow(() -> conflict("This resource has no active booking policy."));
            if (policy.graphWorkflow()) throw invalid("Submit this booking from Reservation policies to use its configured workflow.");
            UUID route = resource.route(actor, policy.defaultRoute(), policy.facultyRoute(), policy.hodRoute(), policy.adminRoute());
            if ((route != null || publication.bookingOnly()) && !edit.workflowId().equals(route)) {
                throw invalid("Use the approval workflow required by this resource.");
            }
            db.sql("""
                    insert into reservations(tenant_id,request_id,resource_id,policy_id,requested_slot,state)
                    values (?,?,?,?,tstzrange(?,?,'[)'),'IN_REVIEW')
                    """).params(actor.tenant(), request, resource.id(), policy.id(), edit.startAt(), edit.endAt()).update();
        }
        for (var stage : stages) reviewer(actor, scope, actor.member(), stage);
        activity.audit(actor, "REQUEST_SUBMITTED", "REQUEST", request, scope.campus(), title);
        queue(actor, request, instance, revision, actor.member(), title, scope, stages.getFirst(), 0);
        db.sql("""
                update idempotency_records set http_status=201,result=jsonb_build_object('id',?::uuid)
                where tenant_id=? and actor_id=? and operation='WORKSPACE_SUBMIT' and client_key=?
                """).params(request, actor.tenant(), actor.member(), requestKey).update();
        return new Outcome(request, "IN_REVIEW");
    }

    private void queue(WorkspaceAccess actor, UUID request, UUID instance, UUID revision, UUID requester, String title,
                       Scope scope, Stage stage, int index) {
        UUID assignee = reviewer(actor, scope, requester, stage);
        UUID execution = db.sql("""
                insert into node_executions(tenant_id,request_id,instance_id,revision_id,node_key,attempt,state,evaluation)
                values (?,?,?,?,?,1,'WAITING',jsonb_build_object('index',?::integer,'label',?::text)) returning id
                """).params(actor.tenant(), request, instance, revision, "review-" + index, index, stage.label()).query(UUID.class).single();
        db.sql("insert into approval_tasks(tenant_id,execution_id,assignee_id,state) values (?,?,?,'PENDING')")
                .params(actor.tenant(), execution, assignee).update();
        activity.audit(actor, "REVIEW_QUEUED", "REQUEST", request, scope.campus(), stage.label());
        activity.notify(actor, assignee, "Review assigned · " + title);
    }

    List<Task> tasks(WorkspaceAccess actor) {
        var reviewRoles = actor.grants().stream().map(WorkspaceAccess.Grant::roleCode).filter(REVIEW_ROLES::contains).distinct().toList();
        if (reviewRoles.isEmpty()) return List.of();
        return db.sql("""
                select t.id,n.request_id,p.snapshot->>'title' as title,p.snapshot->>'purpose' as purpose,
                       n.evaluation->>'label' as stage,s.name as resource_name,t.version,t.due_at,
                       m.display_name as requester_name,lower(b.requested_slot) as start_at,upper(b.requested_slot) as end_at,
                       p.snapshot->'booking'->>'kind' as booking_kind,p.snapshot->'booking'->>'course' as course,
                       p.snapshot->>'sectionLabel' as section_label,(p.snapshot->'booking'->>'attendees')::integer as attendees,
                       s.capacity
                from approval_tasks t join node_executions n on (n.tenant_id,n.id)=(t.tenant_id,t.execution_id)
                join request_revisions p on (p.tenant_id,p.id)=(n.tenant_id,n.revision_id)
                join requests r on (r.tenant_id,r.id)=(n.tenant_id,n.request_id)
                join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                join memberships m on (m.tenant_id,m.id)=(r.tenant_id,r.requester_id)
                left join departments department on (department.tenant_id,department.id)=(d.tenant_id,d.department_id)
                left join reservations b on (b.tenant_id,b.request_id)=(n.tenant_id,n.request_id)
                left join resources s on (s.tenant_id,s.id)=(b.tenant_id,b.resource_id)
                cross join lateral (select v.graph->'stages'->((n.evaluation->>'index')::int) as config) stage
                where t.tenant_id=:tenant and t.assignee_id=:member and t.state='PENDING'
                  and stage.config->>'role' in (:roles) and exists (
                    select from role_grants g where (g.tenant_id,g.membership_id)=(t.tenant_id,t.assignee_id)
                    and g.role_code=stage.config->>'role' and g.revoked_at is null and g.valid_from<=now()
                    and (g.valid_until is null or g.valid_until>now())
                    and case stage.config->>'scope'
                        when 'CAMPUS' then g.campus_id=coalesce(s.campus_id,department.campus_id)
                        when 'DEPARTMENT' then g.department_id=coalesce(s.department_id,d.department_id)
                        when 'LABORATORY' then g.laboratory_id=s.laboratory_id
                        when 'INSTITUTION' then num_nonnulls(g.campus_id,g.department_id,g.club_id,g.laboratory_id)=0
                        else false end)
                order by p.submitted_at desc,t.id limit 100
                """).param("tenant",actor.tenant()).param("member",actor.member()).param("roles",reviewRoles).query(Task.class).list();
    }

    Outcome decide(WorkspaceAccess actor, UUID task, Decision edit) {
        if (edit.outcome() == null || !Set.of("APPROVE", "REJECT", "RETURN").contains(edit.outcome())) throw invalid("Choose a review decision.");
        String reason = edit.outcome().equals("APPROVE") && (edit.reason() == null || edit.reason().isBlank())
                ? null : required(edit.reason(), 1500, "Decision reason");
        UUID request = db.sql("""
                select n.request_id from approval_tasks t join node_executions n on (n.tenant_id,n.id)=(t.tenant_id,t.execution_id)
                join requests r on (r.tenant_id,r.id)=(n.tenant_id,n.request_id)
                join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                where t.tenant_id=? and t.id=? and t.assignee_id=? and jsonb_exists(v.graph,'stages')
                """).params(actor.tenant(), task, actor.member()).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
        lockInstance(actor, request);
        db.sql("select id from requests where tenant_id=? and id=? for update").params(actor.tenant(), request).query(UUID.class).single();
        var row = db.sql("""
                select r.id,r.requester_id,r.workflow_version_id,r.state,n.instance_id,n.revision_id,p.snapshot->>'title' title,
                       b.id reservation_id,b.resource_id,d.department_id,v.graph::text,t.assignee_id,n.id execution_id,
                       t.version task_version,t.state task_state,(n.evaluation->>'index')::int stage
                from approval_tasks t join node_executions n on (n.tenant_id,n.id)=(t.tenant_id,t.execution_id)
                join requests r on (r.tenant_id,r.id)=(n.tenant_id,n.request_id)
                join request_revisions p on (p.tenant_id,p.id)=(n.tenant_id,n.revision_id)
                join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                left join reservations b on (b.tenant_id,b.request_id)=(r.tenant_id,r.id)
                where t.tenant_id=? and t.id=? for update of t
                """).params(actor.tenant(), task).query(Execution.class).single();
        if (!row.state().equals("IN_REVIEW") || !row.taskState().equals("PENDING") || row.taskVersion() != edit.version()) {
            throw conflict("This task has already changed. Refresh the approval inbox.");
        }
        var resource = row.resourceId() == null ? null : catalog.resource(actor, row.resourceId());
        var scope = scope(actor, row.departmentId(), resource);
        var stages = stages(row.graph());
        var stage = stages.get(row.stage());
        boolean eligible = actor.grants().stream().anyMatch(g -> g.roleCode().equals(stage.role()) && switch (stage.scope()) {
            case "CAMPUS" -> scope.campus() != null && scope.campus().equals(g.campusId());
            case "DEPARTMENT" -> scope.department() != null && scope.department().equals(g.departmentId());
            case "LABORATORY" -> scope.laboratory() != null && scope.laboratory().equals(g.laboratoryId());
            default -> g.matches(null, null, null);
        });
        if (!eligible || actor.member().equals(row.requesterId())) throw forbidden();
        db.sql("insert into decisions(tenant_id,task_id,actor_id,outcome,reason) values (?,?,?,?,?)")
                .params(actor.tenant(), task, actor.member(), edit.outcome(), reason).update();
        db.sql("update approval_tasks set state='DECIDED',version=version+1 where tenant_id=? and id=?")
                .params(actor.tenant(), task).update();
        db.sql("update node_executions set state='COMPLETED' where tenant_id=? and id=?")
                .params(actor.tenant(), row.executionId()).update();
        activity.audit(actor, "REVIEW_" + edit.outcome(), "REQUEST", request, scope.campus(), reason == null ? stage.label() : stage.label() + " · " + reason);
        if (edit.outcome().equals("APPROVE") && row.stage() + 1 < stages.size()) {
            queue(actor, request, row.instanceId(), row.revisionId(), row.requesterId(), row.title(), scope, stages.get(row.stage() + 1), row.stage() + 1);
            return new Outcome(request, "IN_REVIEW");
        }

        String state = switch (edit.outcome()) {
            case "RETURN" -> "RETURNED";
            case "REJECT" -> "REJECTED";
            default -> resource == null ? "COMPLETED" : allocate(actor, row);
        };
        db.sql("update workflow_instances set state=?,version=version+1 where tenant_id=? and id=?")
                .params(state.equals("RETURNED") ? "SUSPENDED" : state.equals("REJECTED") ? "REJECTED" : "COMPLETED",
                        actor.tenant(), row.instanceId()).update();
        db.sql("update requests set state=?,version=version+1 where tenant_id=? and id=?")
                .params(state, actor.tenant(), request).update();
        if (row.reservationId() != null) {
            String booking = switch (state) {
                case "CONFIRMED" -> "CONFIRMED";
                case "ALLOCATION_CONFLICT" -> "CONFLICT";
                case "REJECTED" -> "REJECTED";
                default -> "IN_REVIEW";
            };
            db.sql("update reservations set state=?,version=version+1 where tenant_id=? and id=?")
                    .params(booking, actor.tenant(), row.reservationId()).update();
        }
        activity.audit(actor, "REQUEST_" + state, "REQUEST", request, scope.campus(), row.title());
        activity.notify(actor, row.requesterId(), row.title() + " · " + state.toLowerCase().replace('_', ' '));
        return new Outcome(request, state);
    }

    private String allocate(WorkspaceAccess actor, Execution row) {
        Timetable.lock(db,actor.tenant());
        boolean scheduled=db.sql("""
                select exists(select from teaching_sessions t
                    join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                    join reservations b on b.tenant_id=t.tenant_id and b.id=?
                    join request_revisions p on p.tenant_id=t.tenant_id and p.id=?
                    where t.tenant_id=? and h.restored_at is null and h.slot && b.requested_slot
                      and (t.faculty_id=? or t.section_id::text=p.snapshot->'booking'->>'sectionId'))
                """).params(row.reservationId(),row.revisionId(),actor.tenant(),row.requesterId()).query(Boolean.class).single();
        if (scheduled) throw conflict("The faculty member or section has a scheduled class at this time. Choose another time.");
        boolean fits = db.sql("""
                select coalesce((p.snapshot->'booking'->>'attendees')::integer,1)<=s.capacity
                from resources s join request_revisions p on p.tenant_id=s.tenant_id
                where s.tenant_id=? and s.id=? and p.id=? for update of s
                """).params(actor.tenant(),row.resourceId(),row.revisionId()).query(Boolean.class).single();
        if (!fits) throw conflict("The venue capacity has changed. Return or reject this request and ask for another venue.");
        boolean allocated = db.sql("select allocate_reservation(?,?)").params(actor.tenant(), row.reservationId())
                .query(Boolean.class).single();
        return allocated ? "CONFIRMED" : "ALLOCATION_CONFLICT";
    }

    private void lockInstance(WorkspaceAccess actor, UUID request) {
        db.sql("select id from workflow_instances where tenant_id=? and request_id=? for update")
                .params(actor.tenant(), request).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
    }

    private static final String REQUESTS = """
            select r.id,p.snapshot->>'title' title,d.name workflow_name,v.number workflow_version,
                   r.state,p.submitted_at,s.name resource_name,lower(b.requested_slot) start_at,upper(b.requested_slot) end_at,
                   (r.requester_id=:member and (r.state in ('IN_REVIEW','RETURNED') or
                       (r.state='CONFIRMED' and lower(b.requested_slot)>now()))) as cancellable
            from requests r
            """ + LATEST_SNAPSHOT + """
            join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
            join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
            left join reservations b on (b.tenant_id,b.request_id)=(r.tenant_id,r.id)
            left join resources s on (s.tenant_id,s.id)=(b.tenant_id,b.resource_id)
            where r.tenant_id=:tenant and jsonb_exists(v.graph,'stages')
            """;

    List<RequestItem> requests(WorkspaceAccess actor, String query) {
        return db.sql(REQUESTS + """
                 and r.requester_id=:member and strpos(lower(p.snapshot->>'title'),lower(:term))>0
                 order by p.submitted_at desc,r.id limit 150
                """).param("tenant", actor.tenant()).param("member", actor.member()).param("term", query).query(RequestItem.class).list();
    }

    RequestDetail detail(WorkspaceAccess actor, UUID id) {
        var item = db.sql(REQUESTS + """
                 and r.id=:id and r.requester_id=:member
                """).param("tenant", actor.tenant()).param("member", actor.member()).param("id", id)
                .query(RequestItem.class).optional().orElseThrow(WorkspaceAccess::notFound);
        var snapshot = db.sql("""
                select snapshot::text from request_revisions where tenant_id=? and request_id=? order by number desc limit 1
                """).params(actor.tenant(), id).query((rs,n)->json.readValue(rs.getString(1),Snapshot.class)).single();
        return new RequestDetail(item, snapshot.purpose(), activity.timeline(actor, id), snapshot.booking(), snapshot.sectionLabel());
    }

    Outcome resubmit(WorkspaceAccess actor, UUID id, Clarification edit) {
        String purpose = required(edit.purpose(), 2000, "Purpose and clarification");
        lockInstance(actor, id);
        record Returned(String state, UUID instanceId, UUID resourceId, UUID departmentId, String graph, OffsetDateTime startAt) {}
        var row = db.sql("""
                select r.state,w.id instance_id,b.resource_id,d.department_id,v.graph::text,lower(b.requested_slot) start_at
                from requests r join workflow_instances w on (w.tenant_id,w.request_id)=(r.tenant_id,r.id)
                join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                left join reservations b on (b.tenant_id,b.request_id)=(r.tenant_id,r.id)
                where r.tenant_id=? and r.id=? and r.requester_id=? and jsonb_exists(v.graph,'stages') for update of r
                """).params(actor.tenant(), id, actor.member()).query(Returned.class).optional()
                .orElseThrow(WorkspaceAccess::notFound);
        if (!row.state().equals("RETURNED")) throw conflict("Only returned requests can be resubmitted.");
        if (row.startAt() != null && !row.startAt().isAfter(OffsetDateTime.now())) {
            throw conflict("The requested time has passed. Submit a new request with another interval.");
        }
        var previous = detail(actor,id);
        String title = previous.request().title();
        var scope = scope(actor, row.departmentId(), row.resourceId() == null ? null : catalog.resource(actor, row.resourceId()));
        var stages = stages(row.graph());
        UUID revision = db.sql("""
                insert into request_revisions(tenant_id,request_id,number,snapshot)
                select ?,?,max(number)+1,?::jsonb from request_revisions where tenant_id=? and request_id=? returning id
                """).params(actor.tenant(), id, json.writeValueAsString(new Snapshot(title, purpose, previous.booking(), previous.sectionLabel())), actor.tenant(), id)
                .query(UUID.class).single();
        db.sql("update requests set state='IN_REVIEW',version=version+1 where tenant_id=? and id=?")
                .params(actor.tenant(), id).update();
        db.sql("update workflow_instances set state='RUNNING',version=version+1 where tenant_id=? and id=?")
                .params(actor.tenant(), row.instanceId()).update();
        activity.audit(actor, "REQUEST_RESUBMITTED", "REQUEST", id, scope.campus(), title);
        queue(actor, id, row.instanceId(), revision, actor.member(), title, scope, stages.getFirst(), 0);
        return new Outcome(id, "IN_REVIEW");
    }

    Outcome cancel(WorkspaceAccess actor, UUID id) {
        lockInstance(actor, id);
        db.sql("select id from requests where tenant_id=? and id=? and requester_id=? for update")
                .params(actor.tenant(), id, actor.member()).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
        var item = detail(actor, id).request();
        if (!item.cancellable()) throw conflict("This request can no longer be cancelled.");
        db.sql("""
                update allocations set active=false where tenant_id=? and active and reservation_id in
                (select id from reservations where tenant_id=? and request_id=?)
                """).params(actor.tenant(), actor.tenant(), id).update();
        db.sql("update reservations set state='CANCELLED',version=version+1 where tenant_id=? and request_id=?")
                .params(actor.tenant(), id).update();
        db.sql("""
                update approval_tasks set state='CANCELLED',version=version+1 where tenant_id=? and state='PENDING' and execution_id in
                (select id from node_executions where tenant_id=? and request_id=?)
                """).params(actor.tenant(), actor.tenant(), id).update();
        db.sql("update node_executions set state='CANCELLED' where tenant_id=? and request_id=? and state='WAITING'")
                .params(actor.tenant(), id).update();
        db.sql("update workflow_instances set state='CANCELLED',version=version+1 where tenant_id=? and request_id=?")
                .params(actor.tenant(), id).update();
        db.sql("update requests set state='CANCELLED',version=version+1 where tenant_id=? and id=?")
                .params(actor.tenant(), id).update();
        activity.audit(actor, "REQUEST_CANCELLED", "REQUEST", id, null, item.title());
        return new Outcome(id, "CANCELLED");
    }
}
