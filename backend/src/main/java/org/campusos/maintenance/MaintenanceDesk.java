package org.campusos.maintenance;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.campusos.audit.AdminAudit;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
public class MaintenanceDesk {
    public record TicketCreate(UUID campusId, UUID resourceId, String location, String category, String description,
                               String priority, String severity, String evidence) {}
    public record TicketTransition(Long expectedVersion, String action, String priority, String severity,
                                   OffsetDateTime dueAt, UUID assigneeId, String notes) {}
    public record TicketEventView(UUID id, String fromState, String toState, UUID actorId, String actorName,
                                  String notes, OffsetDateTime occurredAt) {}
    public record ClosureView(UUID id, UUID resourceId, OffsetDateTime start, OffsetDateTime end,
                              String reason, OffsetDateTime restoredAt, boolean active) {}
    public record TicketView(UUID id, UUID campusId, String campusName, String zone, UUID resourceId,
                               String resourceName, UUID departmentId, UUID laboratoryId, String location,
                               String category, String description, String priority, String severity,
                               UUID reporterId, String reporterName, UUID assigneeId, String assigneeName,
                               OffsetDateTime dueAt, String slaStatus, OffsetDateTime escalatedAt, String state,
                               String resolutionNotes, long version, boolean owned, boolean assigned,
                               List<TicketEventView> events, List<ClosureView> closures) {}
    public record TicketLock(UUID id, UUID campusId, UUID resourceId, UUID departmentId, UUID laboratoryId,
                             String state, String priority, String severity, UUID assigneeId,
                             OffsetDateTime dueAt, String resolutionNotes, long version) {}

    private static final List<String> PRIORITIES = List.of("LOW", "NORMAL", "HIGH", "URGENT");
    private static final List<String> SEVERITIES = List.of("LOW", "MODERATE", "HIGH", "CRITICAL");

    private final JdbcClient db;
    private final ObjectMapper mapper;
    private final AdminAudit audit;

    public MaintenanceDesk(JdbcClient db, ObjectMapper mapper, AdminAudit audit) {
        this.db = db;
        this.mapper = mapper;
        this.audit = audit;
    }

    public TicketView create(UUID tenant, UUID actor, TicketCreate input) {
        if (input == null || blank(input.category()) || input.category().strip().length() > 80
                || blank(input.description()) || input.description().strip().length() > 2000) {
            throw invalid("Supply a category (up to 80 chars) and description (up to 2000 chars)");
        }
        String priority = input.priority() == null || input.priority().isBlank() ? "NORMAL" : input.priority().strip();
        String severity = input.severity() == null || input.severity().isBlank() ? "MODERATE" : input.severity().strip();
        if (!PRIORITIES.contains(priority) || !SEVERITIES.contains(severity)) {
            throw invalid("Supply valid priority and severity values");
        }
        UUID campusId = input.campusId();
        if (input.resourceId() != null) {
            UUID resourceCampus = db.sql("select campus_id from resources where tenant_id=? and id=? and status<>'RETIRED'")
                    .params(tenant, input.resourceId()).query(UUID.class).optional().orElseThrow(MaintenanceDesk::missing);
            if (campusId != null && !campusId.equals(resourceCampus)) {
                throw invalid("Campus does not match the selected resource");
            }
            campusId = resourceCampus;
        } else {
            if (campusId == null || blank(input.location())) {
                throw invalid("Choose a resource or supply a campus and location");
            }
            if (!db.sql("select exists(select from campuses where tenant_id=? and id=?)").params(tenant, campusId).query(Boolean.class).single()) {
                throw missing();
            }
        }
        String location = blank(input.location()) ? null : input.location().strip();
        UUID id = db.sql("""
                insert into maintenance_tickets(tenant_id,reporter_id,campus_id,resource_id,location,category,description,priority,severity,state,version)
                values (?,?,?,?,?,?,?,?,?,'OPEN'::ticket_state,0) returning id
                """).params(tenant, actor, campusId, input.resourceId(), location,
                input.category().strip(), input.description().strip(), priority, severity).query(UUID.class).single();
        String initialNote = blank(input.evidence()) ? "Ticket opened" : "Evidence: " + input.evidence().strip();
        recordEvent(tenant, id, actor, null, "OPEN", initialNote);
        emit(tenant, actor, id, "TICKET_OPENED", Map.of("campusId", campusId, "priority", priority, "severity", severity));
        return get(tenant, actor, id);
    }

    public List<TicketView> listVisible(UUID tenant, UUID actor, boolean institutionWide,
                                        List<UUID> dispatchCampuses, List<UUID> managedCampuses,
                                        List<UUID> managedDepartments, List<UUID> managedLabs) {
        record TicketRow(UUID id, UUID campusId, String campusName, String zone, UUID resourceId,
                         String resourceName, UUID departmentId, UUID laboratoryId, String location,
                         String category, String description, String priority, String severity,
                         UUID reporterId, String reporterName, UUID assigneeId, String assigneeName,
                         OffsetDateTime dueAt, OffsetDateTime escalatedAt, String state,
                         String resolutionNotes, long version) {}
        StringBuilder sql = new StringBuilder("""
                select t.id, t.campus_id, c.name as campus_name, c.iana_zone as zone,
                       t.resource_id, r.name as resource_name, r.department_id, r.laboratory_id,
                       t.location, t.category, t.description, t.priority, t.severity,
                       t.reporter_id, rep.display_name as reporter_name,
                       t.assignee_id, asg.display_name as assignee_name,
                       t.due_at, t.escalated_at, t.state::text, t.resolution_notes, t.version
                from maintenance_tickets t
                join campuses c on (c.tenant_id,c.id)=(t.tenant_id,t.campus_id)
                join memberships rep on (rep.tenant_id,rep.id)=(t.tenant_id,t.reporter_id)
                left join memberships asg on (asg.tenant_id,asg.id)=(t.tenant_id,t.assignee_id)
                left join resources r on (r.tenant_id,r.id)=(t.tenant_id,t.resource_id)
                where t.tenant_id=:tenant
                """);
        if (!institutionWide) {
            sql.append(" and (t.reporter_id=:actor or t.assignee_id=:actor");
            if (!dispatchCampuses.isEmpty()) sql.append(" or t.campus_id in (:dispatchCampuses)");
            if (!managedCampuses.isEmpty()) sql.append(" or r.campus_id in (:managedCampuses)");
            if (!managedDepartments.isEmpty()) sql.append(" or r.department_id in (:managedDepartments)");
            if (!managedLabs.isEmpty()) sql.append(" or r.laboratory_id in (:managedLabs)");
            sql.append(")");
        }
        sql.append(" order by case when t.state in ('RESOLVED','CLOSED','CANCELLED') then 1 else 0 end, t.due_at asc nulls last, t.id desc");
        var query = db.sql(sql.toString()).param("tenant", tenant);
        if (!institutionWide) {
            query = query.param("actor", actor);
            if (!dispatchCampuses.isEmpty()) query = query.param("dispatchCampuses", dispatchCampuses);
            if (!managedCampuses.isEmpty()) query = query.param("managedCampuses", managedCampuses);
            if (!managedDepartments.isEmpty()) query = query.param("managedDepartments", managedDepartments);
            if (!managedLabs.isEmpty()) query = query.param("managedLabs", managedLabs);
        }
        var rows = query.query(TicketRow.class).list();
        if (rows.isEmpty()) return List.of();
        List<UUID> ids = rows.stream().map(TicketRow::id).toList();
        var eventsByTicket = loadEvents(tenant, ids);
        var closuresByTicket = loadClosures(tenant, ids);
        return rows.stream().map(row -> {
            var events = eventsByTicket.getOrDefault(row.id(), List.of());
            var closures = closuresByTicket.getOrDefault(row.id(), List.of());
            return new TicketView(
                    row.id(), row.campusId(), row.campusName(), row.zone(), row.resourceId(),
                    row.resourceName(), row.departmentId(), row.laboratoryId(), row.location(),
                    row.category(), row.description(), row.priority(), row.severity(),
                    row.reporterId(), row.reporterName(), row.assigneeId(), row.assigneeName(),
                    row.dueAt(), computeSlaStatus(row.state(), row.dueAt(), events), row.escalatedAt(),
                    row.state(), row.resolutionNotes(), row.version(),
                    actor.equals(row.reporterId()), actor.equals(row.assigneeId()),
                    events, closures);
        }).toList();
    }

    public TicketView get(UUID tenant, UUID actor, UUID id) {
        record TicketRow(UUID id, UUID campusId, String campusName, String zone, UUID resourceId,
                         String resourceName, UUID departmentId, UUID laboratoryId, String location,
                         String category, String description, String priority, String severity,
                         UUID reporterId, String reporterName, UUID assigneeId, String assigneeName,
                         OffsetDateTime dueAt, OffsetDateTime escalatedAt, String state,
                         String resolutionNotes, long version) {}
        var row = db.sql("""
                select t.id, t.campus_id, c.name as campus_name, c.iana_zone as zone,
                       t.resource_id, r.name as resource_name, r.department_id, r.laboratory_id,
                       t.location, t.category, t.description, t.priority, t.severity,
                       t.reporter_id, rep.display_name as reporter_name,
                       t.assignee_id, asg.display_name as assignee_name,
                       t.due_at, t.escalated_at, t.state::text, t.resolution_notes, t.version
                from maintenance_tickets t
                join campuses c on (c.tenant_id,c.id)=(t.tenant_id,t.campus_id)
                join memberships rep on (rep.tenant_id,rep.id)=(t.tenant_id,t.reporter_id)
                left join memberships asg on (asg.tenant_id,asg.id)=(t.tenant_id,t.assignee_id)
                left join resources r on (r.tenant_id,r.id)=(t.tenant_id,t.resource_id)
                where t.tenant_id=? and t.id=?
                """).params(tenant, id).query(TicketRow.class).optional().orElseThrow(MaintenanceDesk::missing);
        var events = loadEvents(tenant, List.of(id)).getOrDefault(id, List.of());
        var closures = loadClosures(tenant, List.of(id)).getOrDefault(id, List.of());
        return new TicketView(
                row.id(), row.campusId(), row.campusName(), row.zone(), row.resourceId(),
                row.resourceName(), row.departmentId(), row.laboratoryId(), row.location(),
                row.category(), row.description(), row.priority(), row.severity(),
                row.reporterId(), row.reporterName(), row.assigneeId(), row.assigneeName(),
                row.dueAt(), computeSlaStatus(row.state(), row.dueAt(), events), row.escalatedAt(),
                row.state(), row.resolutionNotes(), row.version(),
                actor.equals(row.reporterId()), actor.equals(row.assigneeId()),
                events, closures);
    }

    public TicketLock lock(UUID tenant, UUID id) {
        return db.sql("""
                select t.id, t.campus_id, t.resource_id, r.department_id, r.laboratory_id,
                       t.state::text, t.priority, t.severity, t.assignee_id, t.due_at, t.resolution_notes, t.version
                from maintenance_tickets t
                left join resources r on (r.tenant_id,r.id)=(t.tenant_id,t.resource_id)
                where t.tenant_id=? and t.id=? for update of t
                """).params(tenant, id).query(TicketLock.class).optional().orElseThrow(MaintenanceDesk::missing);
    }

    public TicketView transition(UUID tenant, UUID actor, TicketLock locked, TicketTransition edit) {
        if (edit == null || edit.expectedVersion() == null || blank(edit.action())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply ticket version and action");
        }
        if (locked.version() != edit.expectedVersion()) {
            throw conflict("Ticket changed; refresh before retrying");
        }
        String action = edit.action().strip();
        String from = locked.state();
        String to = from;
        String priority = locked.priority();
        String severity = locked.severity();
        OffsetDateTime dueAt = locked.dueAt();
        UUID assigneeId = locked.assigneeId();
        String resolutionNotes = locked.resolutionNotes();
        boolean escalated = false;
        String note = blank(edit.notes()) ? null : edit.notes().strip();

        switch (action) {
            case "TRIAGE" -> {
                if (!List.of("OPEN", "REOPENED").contains(from)) throw conflict("Only open or reopened tickets can be triaged");
                priority = blank(edit.priority()) ? priority : edit.priority().strip();
                severity = blank(edit.severity()) ? severity : edit.severity().strip();
                if (!PRIORITIES.contains(priority) || !SEVERITIES.contains(severity)) {
                    throw invalid("Supply valid priority and severity values");
                }
                dueAt = edit.dueAt() != null ? validateDue(edit.dueAt()) : computeSlaDue(priority, severity);
                to = "TRIAGED";
                assigneeId = null;
                if (note == null) note = "Triaged (" + priority + " / " + severity + ")";
            }
            case "ASSIGN" -> {
                if (!List.of("TRIAGED", "ASSIGNED", "IN_PROGRESS").contains(from)) {
                    throw conflict("Triage the ticket before assigning a technician");
                }
                if (edit.assigneeId() == null) throw invalid("Choose an eligible technician");
                assigneeId = edit.assigneeId();
                to = "ASSIGNED";
                if (note == null) note = "Technician assigned";
            }
            case "START" -> {
                if (!"ASSIGNED".equals(from)) throw conflict("Only assigned tickets can be started");
                to = "IN_PROGRESS";
                if (note == null) note = "Work started";
            }
            case "RESOLVE" -> {
                if (!"IN_PROGRESS".equals(from)) throw conflict("Start work before resolving the ticket");
                if (note == null) throw invalid("Supply resolution notes");
                resolutionNotes = note;
                to = "RESOLVED";
            }
            case "CLOSE" -> {
                if (!"RESOLVED".equals(from)) throw conflict("Only resolved tickets can be closed");
                to = "CLOSED";
                if (note == null) note = "Resolution verified and ticket closed";
            }
            case "REOPEN" -> {
                if (!List.of("RESOLVED", "CLOSED").contains(from)) throw conflict("Only resolved or closed tickets can be reopened");
                if (note == null) throw invalid("Supply a reason for reopening");
                to = "REOPENED";
                resolutionNotes = null;
            }
            case "ESCALATE" -> {
                if (List.of("RESOLVED", "CLOSED", "CANCELLED").contains(from)) {
                    throw conflict("Completed or cancelled tickets cannot be escalated");
                }
                if (note == null) throw invalid("Supply an escalation reason");
                priority = blank(edit.priority()) ? "URGENT" : edit.priority().strip();
                if (!PRIORITIES.contains(priority)) throw invalid("Supply a valid priority");
                if (edit.dueAt() != null) dueAt = validateDue(edit.dueAt());
                else if (dueAt == null) dueAt = computeSlaDue(priority, severity);
                escalated = true;
                note = "Escalated: " + note;
            }
            case "CANCEL" -> {
                if (List.of("RESOLVED", "CLOSED", "CANCELLED").contains(from)) {
                    throw conflict("Completed or already cancelled tickets cannot be cancelled");
                }
                if (note == null) throw invalid("Supply a cancellation reason");
                to = "CANCELLED";
            }
            default -> throw invalid("Unknown ticket transition: " + action);
        }

        db.sql("""
                update maintenance_tickets
                set priority=?, severity=?, due_at=?, assignee_id=?, state=?::ticket_state,
                    resolution_notes=?, escalated_at=case when ? then clock_timestamp() else escalated_at end,
                    version=version+1
                where tenant_id=? and id=?
                """).params(priority, severity, dueAt, assigneeId, to, resolutionNotes, escalated, tenant, locked.id()).update();
        recordEvent(tenant, locked.id(), actor, from, to, note);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("fromState", from);
        payload.put("toState", to);
        payload.put("priority", priority);
        payload.put("severity", severity);
        if (assigneeId != null) payload.put("assigneeId", assigneeId);
        if (dueAt != null) payload.put("dueAt", dueAt.toString());
        emit(tenant, actor, locked.id(), "TICKET_" + action, payload);
        return get(tenant, actor, locked.id());
    }

    public TicketView recordClosureActivity(UUID tenant, UUID actor, TicketLock locked, String eventType, String note, UUID closureId) {
        db.sql("update maintenance_tickets set version=version+1 where tenant_id=? and id=?")
                .params(tenant, locked.id()).update();
        recordEvent(tenant, locked.id(), actor, locked.state(), locked.state(), note);
        emit(tenant, actor, locked.id(), eventType, Map.of("closureId", closureId, "resourceId", locked.resourceId()));
        return get(tenant, actor, locked.id());
    }

    private void recordEvent(UUID tenant, UUID ticketId, UUID actor, String fromState, String toState, String notes) {
        db.sql("""
                insert into ticket_events(tenant_id,ticket_id,actor_id,from_state,to_state,notes)
                values (?,?,?,?::ticket_state,?::ticket_state,?)
                """).params(tenant, ticketId, actor, fromState, toState, notes).update();
    }

    private void emit(UUID tenant, UUID actor, UUID ticketId, String type, Object payload) {
        audit.record(tenant, actor, type, "MAINTENANCE_TICKET", ticketId, payload);
        db.sql("""
                insert into outbox_events(tenant_id,event_type,aggregate_id,schema_version,payload,state,trace_id)
                values (?,?,?,1,?::jsonb,'PENDING',?)
                """).params(tenant, type, ticketId, mapper.writeValueAsString(payload), UUID.randomUUID().toString()).update();
    }

    private Map<UUID, List<TicketEventView>> loadEvents(UUID tenant, List<UUID> ticketIds) {
        record EventRow(UUID id, UUID ticketId, String fromState, String toState, UUID actorId,
                        String actorName, String notes, OffsetDateTime occurredAt) {}
        var rows = db.sql("""
                select e.id, e.ticket_id, e.from_state::text, e.to_state::text, e.actor_id,
                       m.display_name as actor_name, e.notes, e.occurred_at
                from ticket_events e
                join memberships m on (m.tenant_id,m.id)=(e.tenant_id,e.actor_id)
                where e.tenant_id=:tenant and e.ticket_id in (:ids)
                order by e.seq asc
                """).param("tenant", tenant).param("ids", ticketIds).query(EventRow.class).list();
        Map<UUID, List<TicketEventView>> grouped = new LinkedHashMap<>();
        for (var r : rows) {
            grouped.computeIfAbsent(r.ticketId(), k -> new ArrayList<>())
                    .add(new TicketEventView(r.id(), r.fromState(), r.toState(), r.actorId(), r.actorName(), r.notes(), r.occurredAt()));
        }
        return grouped;
    }

    private Map<UUID, List<ClosureView>> loadClosures(UUID tenant, List<UUID> ticketIds) {
        record ClosureRow(UUID id, UUID ticketId, UUID resourceId, OffsetDateTime start, OffsetDateTime end,
                          String reason, OffsetDateTime restoredAt, boolean active) {}
        var rows = db.sql("""
                select id, ticket_id, resource_id, lower(slot) as start, upper(slot) as end,
                       reason, restored_at,
                       (restored_at is null and (upper_inf(slot) or upper(slot) > clock_timestamp())) as active
                from resource_closures
                where tenant_id=:tenant and ticket_id in (:ids)
                order by lower(slot) desc, id desc
                """).param("tenant", tenant).param("ids", ticketIds).query(ClosureRow.class).list();
        Map<UUID, List<ClosureView>> grouped = new LinkedHashMap<>();
        for (var r : rows) {
            grouped.computeIfAbsent(r.ticketId(), k -> new ArrayList<>())
                    .add(new ClosureView(r.id(), r.resourceId(), r.start(), r.end(), r.reason(), r.restoredAt(), r.active()));
        }
        return grouped;
    }

    private static OffsetDateTime computeSlaDue(String priority, String severity) {
        int hours;
        if ("URGENT".equals(priority) || "CRITICAL".equals(severity)) hours = 4;
        else if ("HIGH".equals(priority) || "HIGH".equals(severity)) hours = 12;
        else if ("NORMAL".equals(priority) || "MODERATE".equals(severity)) hours = 48;
        else hours = 72;
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS).plusHours(hours);
    }

    private static OffsetDateTime validateDue(OffsetDateTime dueAt) {
        if (dueAt.getNano() % 1000 != 0 || !dueAt.toInstant().isAfter(Instant.now())) {
            throw invalid("Supply a future SLA deadline with valid offset");
        }
        return dueAt;
    }

    private static String computeSlaStatus(String state, OffsetDateTime dueAt, List<TicketEventView> events) {
        if ("CANCELLED".equals(state)) return "CANCELLED";
        if (dueAt == null) return "UNSET";
        if ("RESOLVED".equals(state) || "CLOSED".equals(state)) {
            OffsetDateTime resolvedAt = null;
            for (int i = events.size() - 1; i >= 0; i--) {
                if ("RESOLVED".equals(events.get(i).toState())) {
                    resolvedAt = events.get(i).occurredAt();
                    break;
                }
            }
            if (resolvedAt == null) return "MET";
            return resolvedAt.toInstant().isAfter(dueAt.toInstant()) ? "RESOLVED_LATE" : "MET";
        }
        Instant now = Instant.now();
        if (now.isAfter(dueAt.toInstant())) return "BREACHED";
        if (Duration.between(now, dueAt.toInstant()).toHours() < 2) return "DUE_SOON";
        return "ON_TRACK";
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static ResponseStatusException invalid(String message) { return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
}
