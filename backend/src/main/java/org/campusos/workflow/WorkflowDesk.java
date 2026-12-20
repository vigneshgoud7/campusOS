package org.campusos.workflow;

import org.campusos.audit.AdminAudit;
import org.campusos.reservation.ReservationDesk;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class WorkflowDesk {
    @FunctionalInterface
    public interface ReviewerLookup { UUID find(String role, String scopeKind, UUID departmentId, UUID clubId, UUID requester, UUID candidate); }
    public record Definition(UUID id, String name, UUID departmentId, long version, Long published, String draftGraph) {}
    public record Publication(UUID id, long number) {}
    public record Event(String kind, String node, UUID actorId, String outcome, String reason, String at) {}
    public record RequestView(UUID id, String state, long version, long publication, UUID definitionId, UUID departmentId,
                              String purpose, String note, List<Event> events) {}
    public record TaskView(UUID id, UUID executionId, UUID requestId, String node, Long version, String purpose, boolean unstaffed) {}
    public record DecisionEdit(Long expectedVersion, String outcome, String reason, String key) {}
    public record Submission(UUID definitionId, UUID departmentId, UUID clubId, String purpose, String note, String key, Long expectedVersion,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                             ReservationDesk.Slot booking) {
        public Submission(UUID definitionId, UUID departmentId, UUID clubId, String purpose, String note, String key, Long expectedVersion) {
            this(definitionId,departmentId,clubId,purpose,note,key,expectedVersion,null);
        }
    }

    private final JdbcClient db;
    private final ObjectMapper mapper;
    private final AdminAudit audit;
    private final ReservationDesk reservations;
    public WorkflowDesk(JdbcClient db, ObjectMapper mapper, AdminAudit audit, ReservationDesk reservations) {
        this.db = db;
        this.mapper = mapper;
        this.audit = audit;
        this.reservations = reservations;
    }

    public List<Definition> list(UUID tenant, boolean drafts) {
        String sql = """
                select d.id,d.name,d.department_id,d.version,
                (select max(v.number) from workflow_versions v where v.tenant_id=d.tenant_id and v.definition_id=d.id) published,
                case when ? then d.draft_graph::text else null end as draft_graph
                from workflow_definitions d where d.tenant_id=? and jsonb_exists(d.draft_graph,'nodes')
                """;
        if (!drafts) sql += " and exists (select 1 from workflow_versions v where v.tenant_id=d.tenant_id and v.definition_id=d.id)";
        return db.sql(sql + " order by d.name,d.id").params(drafts, tenant).query(Definition.class).list();
    }

    public UUID create(UUID tenant, String name, UUID departmentId) {
        requireName(name);
        return db.sql("""
                insert into workflow_definitions(tenant_id,department_id,name,draft_graph,version)
                values (?,?,?,?::jsonb,0) returning id
                """).params(tenant, departmentId, name.strip(), departmentId == null ? ApprovalGraph.DEFAULT.replace("DEPARTMENT","INSTITUTION") : ApprovalGraph.DEFAULT).query(UUID.class).single();
    }

    public void saveDraft(UUID tenant, UUID id, long expected, JsonNode graph) {
        ApprovalGraph.read(graph);
        if (db.sql("update workflow_definitions set draft_graph=?::jsonb, version=version+1 where tenant_id=? and id=? and version=? and jsonb_exists(draft_graph,'nodes')")
                .params(mapper.writeValueAsString(graph), tenant, id, expected).update() != 1) throw stale();
    }

    public Publication publishGraph(UUID tenant, UUID actor, UUID id, long expected, JsonNode submitted) {
        record Row(long version, String draft, UUID departmentId) {}
        var row = db.sql("select version, draft_graph::text as draft, department_id from workflow_definitions where tenant_id=? and id=? and jsonb_exists(draft_graph,'nodes') for update")
                .params(tenant, id).query(Row.class).optional().orElseThrow(() -> missing());
        if (row.version() != expected) throw stale();
        JsonNode graph = submitted != null ? submitted : mapper.readValue(row.draft(), JsonNode.class);
        var validated = ApprovalGraph.read(graph);
        if (row.departmentId() == null && validated.nodes().stream().anyMatch(n -> "REVIEW".equals(n.type())
                && ("DEPARTMENT".equals(n.scope()) || "CAMPUS".equals(n.scope()))))
            throw ApprovalGraph.invalid("Department and campus review rules require a department workflow");
        String json = mapper.writeValueAsString(graph);
        long number = db.sql("select coalesce(max(number),0)+1 from workflow_versions where tenant_id=? and definition_id=?")
                .params(tenant, id).query(Long.class).single();
        UUID publication = db.sql("""
                insert into workflow_versions(tenant_id,definition_id,number,graph,publisher_id)
                values (?,?,?,?::jsonb,?) returning id
                """).params(tenant, id, number, json, actor).query(UUID.class).single();
        db.sql("update workflow_definitions set draft_graph=?::jsonb, version=version+1 where tenant_id=? and id=?")
                .params(json, tenant, id).update();
        return new Publication(publication, number);
    }

    public RequestView submit(UUID tenant, UUID actor, Submission body, ReviewerLookup reviewers) {
        if (body.definitionId() == null || body.purpose() == null || body.purpose().isBlank() || body.purpose().length() > 160)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a workflow and a purpose");
        record Published(UUID id, long number, String graph, UUID departmentId) {}
        var published = db.sql("""
                select v.id, v.number, v.graph::text as graph, d.department_id
                from workflow_versions v join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                where v.tenant_id=? and v.definition_id=? and jsonb_exists(v.graph,'nodes') order by v.number desc limit 1
                """).params(tenant, body.definitionId()).query(Published.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Publish the workflow before submitting"));
        if (body.departmentId() != null && !body.departmentId().equals(published.departmentId()))
            throw ApprovalGraph.invalid("Use the published workflow department");
        UUID department = published.departmentId();
        if (body.clubId() != null && !db.sql("""
                select exists(select from clubs c where c.tenant_id=? and c.id=? and
                    (?::uuid is null or c.campus_id=(select campus_id from departments where tenant_id=? and id=?)))
                """).params(tenant,body.clubId(),department,tenant,department).query(Boolean.class).single())
            throw ApprovalGraph.invalid("Choose a club in the workflow scope");
        JsonNode snapshot = snapshot(department, body.clubId(), body.purpose(), body.note());
        ApprovalGraph.Document graph = ApprovalGraph.read(mapper.readValue(published.graph(), JsonNode.class));
        return once(tenant, actor, "REQUEST_SUBMIT", body.key(), fingerprint(body), () -> {
            UUID request = db.sql("""
                    insert into requests(tenant_id,requester_id,workflow_version_id,club_id,state,version)
                    values (?,?,?,?,'IN_REVIEW',0) returning id
                    """).params(tenant, actor, published.id(), body.clubId()).query(UUID.class).single();
            if (body.booking()!=null) {
                reservations.request(tenant,request,body.definitionId(),body.booking());
                ((ObjectNode)snapshot).set("booking",mapper.valueToTree(body.booking()));
            }
            UUID revision = db.sql("""
                    insert into request_revisions(tenant_id,request_id,number,snapshot) values (?,?,1,?::jsonb) returning id
                    """).params(tenant, request, snapshot.toString()).query(UUID.class).single();
            UUID instance = db.sql("""
                    insert into workflow_instances(tenant_id,request_id,state,version) values (?,?,'RUNNING',0) returning id
                    """).params(tenant, request).query(UUID.class).single();
            advance(tenant, actor, actor, request, instance, revision, graph, ApprovalGraph.start(graph), snapshot, reviewers);
            audit.record(tenant, actor, "REQUEST_SUBMITTED", "REQUEST", request, published.number());
            return detail(tenant, actor, request, true);
        });
    }

    public RequestView resubmit(UUID tenant, UUID actor, UUID requestId, Submission body, ReviewerLookup reviewers) {
        return once(tenant, actor, "REQUEST_RESUBMIT", body.key(), fingerprint(body) + requestId, () -> {
            var request = lockRequest(tenant, requestId);
            if (!request.requesterId().equals(actor)) throw denied();
            if (!"RETURNED".equals(request.state())) throw stale();
            if (body.expectedVersion() == null || request.version() != body.expectedVersion()) throw stale();
            if (body.clubId() != null && !body.clubId().equals(request.clubId())) throw ApprovalGraph.invalid("The request club is fixed");
            JsonNode snapshot = snapshot(request.departmentId(), request.clubId(),
                    body.purpose() != null ? body.purpose() : request.purpose(), body.note());
            if (body.booking()!=null) throw ApprovalGraph.invalid("The submitted booking interval is fixed");
            var original=mapper.readTree(request.snapshot()).get("booking");
            if (original!=null) ((ObjectNode)snapshot).set("booking",original);
            var published = publication(tenant, request.workflowVersionId());
            var graph = ApprovalGraph.read(mapper.readValue(published.graph(), JsonNode.class));
            int number = db.sql("select coalesce(max(number),0)+1 from request_revisions where tenant_id=? and request_id=?")
                    .params(tenant, requestId).query(Integer.class).single();
            UUID revision = db.sql("insert into request_revisions(tenant_id,request_id,number,snapshot) values (?,?,?,?::jsonb) returning id")
                    .params(tenant, requestId, number, snapshot.toString()).query(UUID.class).single();
            db.sql("update requests set state='IN_REVIEW', version=version+1 where tenant_id=? and id=?")
                    .params(tenant, requestId).update();
            db.sql("update workflow_instances set state='RUNNING', version=version+1 where tenant_id=? and request_id=?")
                    .params(tenant, requestId).update();
            UUID instance = request.instanceId();
            advance(tenant, actor, actor, requestId, instance, revision, graph, ApprovalGraph.start(graph), snapshot, reviewers);
            audit.record(tenant, actor, "REQUEST_RESUBMITTED", "REQUEST", requestId, number);
            return detail(tenant, actor, requestId, true);
        });
    }

    public RequestView decide(UUID tenant, UUID actor, UUID taskId, DecisionEdit edit, ReviewerLookup reviewers) {
        if (edit.outcome() == null || !List.of("APPROVE", "REJECT", "RETURN").contains(edit.outcome()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose APPROVE, REJECT or RETURN");
        if ("REJECT".equals(edit.outcome()) && (edit.reason() == null || edit.reason().isBlank()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rejection needs a reason");
        return once(tenant, actor, "TASK_DECISION", edit.key(), fingerprint(edit) + taskId, () -> {
            record Hint(UUID instanceId) {}
            var hint = db.sql("""
                    select e.instance_id from approval_tasks t
                    join node_executions e on (e.tenant_id,e.id)=(t.tenant_id,t.execution_id)
                    where t.tenant_id=? and t.id=?
                    """).params(tenant, taskId).query(Hint.class).optional().orElseThrow(() -> missing());
            db.sql("select id from workflow_instances where tenant_id=? and id=? for update")
                    .params(tenant, hint.instanceId()).query(UUID.class).single();
            record Task(UUID id, UUID executionId, UUID assigneeId, String state, long version, UUID requestId, UUID instanceId,
                        UUID revisionId, String nodeKey) {}
            var task = db.sql("""
                    select t.id,t.execution_id,t.assignee_id,t.state,t.version,e.request_id,e.instance_id,e.revision_id,e.node_key
                    from approval_tasks t join node_executions e on (e.tenant_id,e.id)=(t.tenant_id,t.execution_id)
                    where t.tenant_id=? and t.id=? for update of t
                    """).params(tenant, taskId).query(Task.class).optional().orElseThrow(() -> missing());
            if (!actor.equals(task.assigneeId())) throw denied();
            if (!"PENDING".equals(task.state())) throw stale();
            if (edit.expectedVersion() == null || task.version() != edit.expectedVersion()) throw stale();
            var request = lockRequest(tenant, task.requestId());
            var published = publication(tenant, request.workflowVersionId());
            var graph = ApprovalGraph.read(mapper.readValue(published.graph(), JsonNode.class));
            JsonNode snapshot = mapper.readValue(request.snapshot(), JsonNode.class);
            var review = graph.node(task.nodeKey());
            UUID department = request.departmentId();
            UUID club = snapshot.has("clubId") ? UUID.fromString(snapshot.get("clubId").asString()) : null;
            if (!actor.equals(reviewers.find(review.role(), review.scope(), department, club, request.requesterId(), actor)))
                throw denied();
            if (db.sql("update approval_tasks set state='DECIDED', version=version+1 where tenant_id=? and id=? and version=? and state='PENDING'")
                    .params(tenant, taskId, edit.expectedVersion()).update() != 1) throw stale();
            try {
                db.sql("insert into decisions(tenant_id,task_id,actor_id,outcome,reason) values (?,?,?,?,?)")
                        .params(tenant, taskId, actor, edit.outcome(), edit.reason()).update();
            } catch (DataIntegrityViolationException duplicate) {
                throw stale();
            }
            db.sql("update node_executions set state='COMPLETED', evaluation=?::jsonb where tenant_id=? and id=?")
                    .params(mapper.writeValueAsString(edit), tenant, task.executionId()).update();
            switch (edit.outcome()) {
                case "RETURN" -> {
                    db.sql("update requests set state='RETURNED', version=version+1 where tenant_id=? and id=?").params(tenant, task.requestId()).update();
                    db.sql("update workflow_instances set state='SUSPENDED', version=version+1 where tenant_id=? and id=?")
                            .params(tenant, task.instanceId()).update();
                }
                case "REJECT" -> {
                    reservations.reject(tenant,task.requestId());
                    db.sql("update requests set state='REJECTED', version=version+1 where tenant_id=? and id=?").params(tenant, task.requestId()).update();
                    db.sql("update workflow_instances set state='REJECTED', version=version+1 where tenant_id=? and id=?")
                            .params(tenant, task.instanceId()).update();
                }
                default -> advance(tenant, actor, request.requesterId(), task.requestId(), task.instanceId(), task.revisionId(),
                        graph, ApprovalGraph.successor(graph, task.nodeKey(), snapshot), snapshot, reviewers);
            }
            audit.record(tenant, actor, "TASK_DECIDED", "APPROVAL_TASK", taskId, edit.outcome());
            return detail(tenant, actor, task.requestId(), true);
        });
    }

    public void assignWaiting(UUID tenant, UUID executionId, ReviewerLookup reviewers) {
        record Waiting(UUID requestId, String nodeKey, String snapshot) {}
        var row = db.sql("""
                select e.request_id,e.node_key,r.snapshot::text as snapshot from node_executions e
                join request_revisions r on (r.tenant_id,r.id)=(e.tenant_id,e.revision_id)
                where e.tenant_id=? and e.id=? and e.state='WAITING' for update of e
                """).params(tenant,executionId).query(Waiting.class).optional().orElseThrow(WorkflowDesk::missing);
        var request = loadRequest(tenant,row.requestId());
        var snapshot = mapper.readTree(row.snapshot());
        var graph = ApprovalGraph.read(mapper.readTree(publication(tenant,request.workflowVersionId()).graph()));
        var rule = graph.node(row.nodeKey());
        UUID club = snapshot.has("clubId") ? UUID.fromString(snapshot.get("clubId").asString()) : null;
        var assignee = reviewers.find(rule.role(),rule.scope(),request.departmentId(),club,request.requesterId(),null);
        if (assignee == null) throw ApprovalGraph.invalid("No eligible reviewer has this role and scope");
        if (db.sql("select exists(select from approval_tasks where tenant_id=? and execution_id=?)")
                .params(tenant,executionId).query(Boolean.class).single()) throw stale();
        db.sql("insert into approval_tasks(tenant_id,execution_id,assignee_id,state,version) values (?,?,?,'PENDING',0)")
                .params(tenant,executionId,assignee).update();
    }

    public List<TaskView> inbox(UUID tenant, UUID actor, boolean publisher) {
        String sql = """
                select t.id,e.id as execution_id,e.request_id,e.node_key as node,t.version,r.snapshot->>'purpose' as purpose,
                (t.id is null) as unstaffed
                from node_executions e
                left join approval_tasks t on (t.tenant_id,t.execution_id)=(e.tenant_id,e.id)
                join request_revisions r on (r.tenant_id,r.id)=(e.tenant_id,e.revision_id)
                join requests req on (req.tenant_id,req.id)=(e.tenant_id,e.request_id)
                join workflow_versions v on (v.tenant_id,v.id)=(req.tenant_id,req.workflow_version_id)
                where e.tenant_id=? and e.state='WAITING' and jsonb_exists(v.graph,'nodes') and (t.assignee_id=? and t.state='PENDING'
                """ + (publisher ? " or t.id is null or (t.assignee_id is null and t.state='PENDING')" : "") + ") order by t.id nulls last";
        return db.sql(sql).params(tenant, actor).query(TaskView.class).list();
    }

    public RequestView detail(UUID tenant, UUID actor, UUID requestId, boolean privileged) {
        var request = loadRequest(tenant, requestId);
        boolean involved = privileged || request.requesterId().equals(actor) || db.sql("""
                select exists(select from approval_tasks t join node_executions e on (e.tenant_id,e.id)=(t.tenant_id,t.execution_id)
                where t.tenant_id=? and e.request_id=? and t.assignee_id=?)
                """).params(tenant, requestId, actor).query(Boolean.class).single();
        if (!involved) throw denied();
        var events = new ArrayList<Event>();
        events.addAll(db.sql("""
                select 'SUBMITTED' as kind, null as node, req.requester_id as actor_id, null as outcome, r.snapshot->>'note' as reason,
                r.submitted_at::text as at
                from request_revisions r join requests req on (req.tenant_id,req.id)=(r.tenant_id,r.request_id)
                where r.tenant_id=? and r.request_id=? order by r.number
                """).params(tenant, requestId).query(Event.class).list());
        events.addAll(db.sql("""
                select 'DECISION' as kind, e.node_key as node, d.actor_id, d.outcome, d.reason, d.decided_at::text as at
                from decisions d join approval_tasks t on (t.tenant_id,t.id)=(d.tenant_id,d.task_id)
                join node_executions e on (e.tenant_id,e.id)=(t.tenant_id,t.execution_id)
                where d.tenant_id=? and e.request_id=? order by d.decided_at, d.id
                """).params(tenant, requestId).query(Event.class).list());
        events.sort(java.util.Comparator.comparing(Event::at));
        return new RequestView(request.id(), request.state(), request.version(), request.publication(), request.definitionId(),
                request.departmentId(), request.purpose(), request.note(), List.copyOf(events));
    }

    public List<RequestView> mine(UUID tenant, UUID actor) {
        return db.sql("""
                select r.id from requests r join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                where r.tenant_id=? and r.requester_id=? and jsonb_exists(v.graph,'nodes') order by r.id
                """)
                .params(tenant, actor).query(UUID.class).list().stream().map(id -> detail(tenant, actor, id, true)).toList();
    }

    private void advance(UUID tenant, UUID actor, UUID requester, UUID request, UUID instance, UUID revision, ApprovalGraph.Document graph,
                         String nodeId, JsonNode snapshot, ReviewerLookup reviewers) {
        var node = graph.node(nodeId);
        switch (node.type()) {
            case "START" -> advance(tenant, actor, requester, request, instance, revision, graph,
                    ApprovalGraph.successor(graph, nodeId, snapshot), snapshot, reviewers);
            case "END", "ACTION" -> {
                if ("ACTION".equals(node.type())) {
                    insertExecution(tenant, request, instance, revision, nodeId, "COMPLETED", snapshot);
                    advance(tenant, actor, requester, request, instance, revision, graph,
                            ApprovalGraph.successor(graph, nodeId, snapshot), snapshot, reviewers);
                    return;
                }
                String state=reservations.finish(tenant,request,actor);
                db.sql("update requests set state=?, version=version+1 where tenant_id=? and id=?").params(state,tenant,request).update();
                db.sql("update workflow_instances set state='COMPLETED', version=version+1 where tenant_id=? and id=?")
                        .params(tenant, instance).update();
            }
            case "CONDITION" -> {
                ObjectNode evaluation = mapper.createObjectNode();
                evaluation.put("next", ApprovalGraph.successor(graph, nodeId, snapshot));
                insertExecution(tenant, request, instance, revision, nodeId, "COMPLETED", evaluation);
                advance(tenant, actor, requester, request, instance, revision, graph,
                        ApprovalGraph.successor(graph, nodeId, snapshot), snapshot, reviewers);
            }
            case "REVIEW" -> {
                UUID execution = insertExecution(tenant, request, instance, revision, nodeId, "WAITING", snapshot);
                UUID department = snapshot != null && snapshot.get("departmentId") != null
                        ? UUID.fromString(snapshot.get("departmentId").asString()) : null;
                UUID club = snapshot != null && snapshot.get("clubId") != null
                        ? UUID.fromString(snapshot.get("clubId").asString()) : null;
                if ("CLUB".equals(node.scope()) && club == null) throw ApprovalGraph.invalid("This review requires a club");
                UUID assignee = reviewers.find(node.role(), node.scope(), department, club, requester, null);
                if (assignee != null) {
                    db.sql("insert into approval_tasks(tenant_id,execution_id,assignee_id,state,version) values (?,?,?,'PENDING',0)")
                            .params(tenant, execution, assignee).update();
                }
            }
            default -> throw ApprovalGraph.invalid("Unknown node type");
        }
    }

    private UUID insertExecution(UUID tenant, UUID request, UUID instance, UUID revision, String node, String state, JsonNode evaluation) {
        return db.sql("""
                insert into node_executions(tenant_id,request_id,instance_id,revision_id,node_key,attempt,state,evaluation)
                values (?,?,?,?,?,1,?,?::jsonb) returning id
                """).params(tenant, request, instance, revision, node, state,
                        evaluation == null ? null : mapper.writeValueAsString(evaluation))
                .query(UUID.class).single();
    }

    private record RequestRow(UUID id, UUID requesterId, String state, long version, UUID workflowVersionId, UUID instanceId,
                              UUID clubId, UUID definitionId, long publication, UUID departmentId, String snapshot, String purpose, String note) {}

    private RequestRow lockRequest(UUID tenant, UUID id) {
        db.sql("select id from workflow_instances where tenant_id=? and request_id=? for update").params(tenant, id).query(UUID.class).optional().orElseThrow(WorkflowDesk::missing);
        return loadRequest(tenant, id);
    }

    private RequestRow loadRequest(UUID tenant, UUID id) {
        return db.sql("""
                select r.id,r.requester_id,r.state,r.version,r.workflow_version_id,i.id as instance_id,r.club_id,
                v.definition_id,v.number as publication,d.department_id,rev.snapshot::text as snapshot,
                rev.snapshot->>'purpose' as purpose, rev.snapshot->>'note' as note
                from requests r
                join workflow_instances i on (i.tenant_id,i.request_id)=(r.tenant_id,r.id)
                join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
                join workflow_definitions d on (d.tenant_id,d.id)=(v.tenant_id,v.definition_id)
                join request_revisions rev on (rev.tenant_id,rev.request_id)=(r.tenant_id,r.id)
                where r.tenant_id=? and r.id=? and jsonb_exists(v.graph,'nodes')
                  and rev.number=(select max(number) from request_revisions x where x.tenant_id=r.tenant_id and x.request_id=r.id)
                """).params(tenant, id).query(RequestRow.class).optional().orElseThrow(() -> missing());
    }

    private record PublishedGraph(UUID id, long number, String graph) {}
    private PublishedGraph publication(UUID tenant, UUID workflowVersionId) {
        return db.sql("select id,number,graph::text as graph from workflow_versions where tenant_id=? and id=?")
                .params(tenant, workflowVersionId).query(PublishedGraph.class).single();
    }

    private JsonNode snapshot(UUID departmentId, UUID clubId, String purpose, String note) {
        if (purpose == null || purpose.isBlank() || purpose.length() > 160) throw ApprovalGraph.invalid("Supply a purpose of up to 160 characters");
        ObjectNode node = mapper.createObjectNode();
        if (departmentId != null) node.put("departmentId", departmentId.toString());
        if (clubId != null) node.put("clubId", clubId.toString());
        node.put("purpose", purpose == null ? "" : purpose.strip());
        if (note != null && !note.isBlank()) node.put("note", note.strip());
        return node;
    }

    private RequestView once(UUID tenant, UUID actor, String operation, String key, String fingerprint, java.util.function.Supplier<RequestView> command) {
        if (key == null || key.isBlank()) return command.get();
        int inserted = db.sql("""
                insert into idempotency_records(tenant_id,actor_id,operation,client_key,fingerprint,expires_at)
                values (?,?,?,?,?, now() + interval '2 days') on conflict (tenant_id,actor_id,operation,client_key) do nothing
                """).params(tenant, actor, operation, key.strip(), fingerprint).update();
        if (inserted == 0) {
            record Stored(String fingerprint, Integer httpStatus, String result) {}
            var stored = db.sql("""
                    select fingerprint, http_status, result::text as result from idempotency_records
                    where tenant_id=? and actor_id=? and operation=? and client_key=?
                    """).params(tenant, actor, operation, key.strip()).query(Stored.class).optional()
                    .orElseThrow(() -> stale());
            if (!fingerprint.equals(stored.fingerprint()) || stored.result() == null) throw stale();
            return mapper.readValue(stored.result(), RequestView.class);
        }
        RequestView result = command.get();
        db.sql("""
                update idempotency_records set http_status=?, result=?::jsonb
                where tenant_id=? and actor_id=? and operation=? and client_key=?
                """).params(commandStatus(result, operation.equals("REQUEST_SUBMIT") ? 201 : 200), mapper.writeValueAsString(result), tenant, actor, operation, key.strip()).update();
        return result;
    }

    public static int commandStatus(RequestView result, int success) {
        return "ALLOCATION_CONFLICT".equals(result.state()) ? 409 : success;
    }

    private String fingerprint(Object body) { return mapper.writeValueAsString(body); }

    private static void requireName(String name) {
        if (name == null || name.isBlank() || name.length() > 160)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a workflow name of up to 160 characters");
    }
    private static ResponseStatusException stale() { return new ResponseStatusException(HttpStatus.CONFLICT, "This record changed. Refresh and retry."); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static ResponseStatusException denied() { return new ResponseStatusException(HttpStatus.FORBIDDEN, "Outside your delegated authority"); }
}
