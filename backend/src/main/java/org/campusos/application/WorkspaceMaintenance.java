package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;

import java.time.OffsetDateTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.campusos.maintenance.MaintenanceDesk;
import org.campusos.reservation.ReservationDesk;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class WorkspaceMaintenance {
    private static final String TICKET_ROWS = """
            select t.*,c.name campus_name,r.name resource_name,r.laboratory_id,m.display_name assignee_name
            from maintenance_tickets t join campuses c on (c.tenant_id,c.id)=(t.tenant_id,t.campus_id)
            left join resources r on (r.tenant_id,r.id)=(t.tenant_id,t.resource_id)
            left join memberships m on (m.tenant_id,m.id)=(t.tenant_id,t.assignee_id)
            where t.tenant_id=?
            """;
    private final JdbcClient db;
    private final WorkspaceCatalog catalog;
    private final WorkspaceActivity activity;
    private final MaintenanceDesk desk;
    private final ReservationDesk reservations;

    WorkspaceMaintenance(JdbcClient db, WorkspaceCatalog catalog, WorkspaceActivity activity, MaintenanceDesk desk,
                         ReservationDesk reservations) {
        this.db = db;
        this.catalog = catalog;
        this.activity = activity;
        this.desk = desk;
        this.reservations = reservations;
    }

    record Ticket(UUID id, UUID campusId, String campusName, UUID resourceId, String resourceName, UUID laboratoryId, String location,
                  String category, String description, String priority, String state, UUID reporterId, UUID assigneeId,
                  String assigneeName, OffsetDateTime dueAt, long version, List<String> transitions) {}
    record TicketEdit(UUID campusId, UUID resourceId, String location, String category, String description, String priority) {}
    record Transition(long version, String state, UUID assigneeId, String notes, OffsetDateTime dueAt, boolean closeResource) {}
    record Technician(UUID id, String displayName) {}
    record TicketEvent(String fromState, String toState, String notes, OffsetDateTime occurredAt) {}

    List<Ticket> tickets(WorkspaceAccess actor, String query) {
        return db.sql(TICKET_ROWS + """
                and strpos(lower(concat(t.category,' ',t.description,' ',t.location,' ',r.name)),lower(?))>0
                order by t.due_at nulls last,t.id
                """).params(actor.tenant(), query).query((rs, row) -> readTicket(actor,rs)).list().stream()
                .filter(t -> canSee(actor, t.campusId(), t.laboratoryId(), t.reporterId(), t.assigneeId()))
                .limit(150).toList();
    }

    Ticket detail(WorkspaceAccess actor, UUID id) {
        return db.sql(TICKET_ROWS + " and t.id=?").params(actor.tenant(),id).query((rs,row) -> readTicket(actor,rs)).optional()
                .filter(t -> canSee(actor,t.campusId(),t.laboratoryId(),t.reporterId(),t.assigneeId())).orElseThrow(WorkspaceAccess::notFound);
    }

    private Ticket readTicket(WorkspaceAccess actor, ResultSet rs) throws SQLException {
        var campus = rs.getObject("campus_id", UUID.class);
        var resource = rs.getObject("resource_id", UUID.class);
        var laboratory = rs.getObject("laboratory_id", UUID.class);
        var reporter = rs.getObject("reporter_id", UUID.class);
        var assignee = rs.getObject("assignee_id", UUID.class);
        String state = rs.getString("state");
        return new Ticket(rs.getObject("id", UUID.class), campus, rs.getString("campus_name"), resource,
                rs.getString("resource_name"), laboratory, rs.getString("location"), rs.getString("category"),
                rs.getString("description"), rs.getString("priority"), state, reporter, assignee,
                rs.getString("assignee_name"), rs.getObject("due_at", OffsetDateTime.class), rs.getLong("version"),
                transitions(actor, campus, laboratory, assignee, state));
    }

    UUID create(WorkspaceAccess actor, TicketEdit edit) {
        String description = required(edit.description(), 2000, "Description");
        String category = required(edit.category(), 100, "Category");
        String location = edit.resourceId() == null ? required(edit.location(), 200, "Location") : null;
        if (edit.campusId() == null || edit.priority() == null || !Set.of("LOW", "NORMAL", "HIGH", "URGENT").contains(edit.priority())) {
            throw invalid("Choose a campus and priority.");
        }
        db.sql("select id from campuses where tenant_id=? and id=?").params(actor.tenant(), edit.campusId())
                .query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
        if (edit.resourceId() != null) {
            var resource = catalog.resource(actor, edit.resourceId());
            if (!resource.campusId().equals(edit.campusId()) || !resource.status().equals("ACTIVE")) {
                throw invalid("Choose an active resource at this campus.");
            }
        }
        UUID id = db.sql("""
                insert into maintenance_tickets(tenant_id,reporter_id,campus_id,resource_id,location,category,
                    description,priority,severity,state)
                values (?,?,?,?,?,?,?,?,'LOW','OPEN') returning id
                """).params(actor.tenant(), actor.member(), edit.campusId(), edit.resourceId(), location, category,
                        description, edit.priority()).query(UUID.class).single();
        log(actor, id, null, "OPEN", null);
        activity.audit(actor, "TICKET_REPORTED", "TICKET", id, edit.campusId(), category);
        return id;
    }

    private record TicketRow(UUID campusId, UUID resourceId, UUID laboratoryId, UUID reporterId, UUID assigneeId, String category,
                             String state, long version, OffsetDateTime dueAt) {}

    private TicketRow ticket(WorkspaceAccess actor, UUID id, boolean lock) {
        var ticket = db.sql("""
                select t.campus_id,t.resource_id,r.laboratory_id,t.reporter_id,t.assignee_id,t.category,t.state::text,t.version,t.due_at
                from maintenance_tickets t left join resources r on (r.tenant_id,r.id)=(t.tenant_id,t.resource_id)
                where t.tenant_id=? and t.id=?
                """ + (lock ? " for update of t" : "")).params(actor.tenant(), id)
                .query(TicketRow.class).optional().orElseThrow(WorkspaceAccess::notFound);
        if (!canSee(actor, ticket.campusId(), ticket.laboratoryId(), ticket.reporterId(), ticket.assigneeId())) throw notFound();
        return ticket;
    }

    private boolean canSee(WorkspaceAccess actor, UUID campus, UUID laboratory, UUID reporter, UUID assignee) {
        return actor.member().equals(reporter) || technician(actor,campus,laboratory,assignee) || actor.dispatches(campus);
    }

    private boolean technician(WorkspaceAccess actor, UUID campus, UUID laboratory, UUID assignee) {
        return actor.member().equals(assignee) && actor.can("TECHNICIAN",campus,null,laboratory);
    }

    private List<String> transitions(WorkspaceAccess actor, UUID campus, UUID laboratory, UUID assignee, String state) {
        boolean dispatcher = actor.dispatches(campus);
        boolean assigned = technician(actor,campus,laboratory,assignee);
        return switch (state) {
            case "OPEN", "REOPENED" -> dispatcher ? List.of("TRIAGED", "CANCELLED") : List.of();
            case "TRIAGED" -> dispatcher ? List.of("ASSIGNED", "CANCELLED") : List.of();
            case "ASSIGNED" -> assigned ? List.of("IN_PROGRESS") : dispatcher ? List.of("CANCELLED") : List.of();
            case "IN_PROGRESS" -> assigned ? List.of("RESOLVED") : dispatcher ? List.of("CANCELLED") : List.of();
            case "RESOLVED" -> dispatcher ? List.of("CLOSED", "REOPENED") : List.of();
            case "CLOSED" -> dispatcher ? List.of("REOPENED") : List.of();
            default -> List.of();
        };
    }

    List<Technician> technicians(WorkspaceAccess actor, UUID id) {
        var ticket = ticket(actor, id, false);
        if (!actor.dispatches(ticket.campusId())) throw forbidden();
        return db.sql("""
                select distinct m.id,m.display_name from memberships m join role_grants g
                  on (g.tenant_id,g.membership_id)=(m.tenant_id,m.id)
                where m.tenant_id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                  and g.role_code='TECHNICIAN' and g.revoked_at is null and g.valid_from<=now()
                  and (g.valid_until is null or g.valid_until>now())
                  and (g.campus_id=? or g.laboratory_id=?) order by m.display_name,m.id
                """).params(actor.tenant(), ticket.campusId(), ticket.laboratoryId()).query(Technician.class).list();
    }

    List<TicketEvent> history(WorkspaceAccess actor, UUID id) {
        ticket(actor, id, false);
        return db.sql("""
                select from_state::text,to_state::text,notes,occurred_at from ticket_events
                where tenant_id=? and ticket_id=? order by occurred_at,id
                """).params(actor.tenant(), id).query(TicketEvent.class).list();
    }

    void transition(WorkspaceAccess actor, UUID id, Transition edit) {
        var ticket = ticket(actor, id, true);
        if (edit.version() != ticket.version()) throw conflict("This ticket changed. Refresh the board.");
        if (edit.state() == null) throw invalid("Choose a ticket status.");
        if (!transitions(actor,ticket.campusId(),ticket.laboratoryId(),ticket.assigneeId(),ticket.state()).contains(edit.state())) throw forbidden();
        String notes = Set.of("RESOLVED", "CANCELLED", "REOPENED").contains(edit.state())
                ? required(edit.notes(), 1500, "Transition notes")
                : edit.notes() == null || edit.notes().isBlank() ? null : required(edit.notes(), 1500, "Transition notes");
        UUID assignee = edit.assigneeId();
        if (edit.state().equals("ASSIGNED")) {
            if (technicians(actor, id).stream().noneMatch(t -> t.id().equals(edit.assigneeId()))) {
                throw invalid("Choose an eligible technician.");
            }
        }
        if (edit.state().equals("TRIAGED")) {
            if (edit.dueAt() == null || !edit.dueAt().isAfter(OffsetDateTime.now())) throw invalid("Choose a future SLA deadline.");
        }
        if (List.of("CLOSED", "CANCELLED").contains(edit.state()) && reservations.hasActiveTicketOutage(actor.tenant(), id)) {
            throw conflict("Restore active resource outages in Maintenance and outages before closing or cancelling this ticket.");
        }
        String action = switch (edit.state()) {
            case "TRIAGED" -> "TRIAGE";
            case "ASSIGNED" -> "ASSIGN";
            case "IN_PROGRESS" -> "START";
            case "RESOLVED" -> "RESOLVE";
            case "CLOSED" -> "CLOSE";
            case "REOPENED" -> "REOPEN";
            case "CANCELLED" -> "CANCEL";
            default -> throw invalid("Choose a valid ticket status.");
        };
        var updated = desk.transition(actor.tenant(), actor.member(), desk.lock(actor.tenant(), id),
                new MaintenanceDesk.TicketTransition(edit.version(), action, null, null, edit.dueAt(), assignee, notes));
        if (edit.state().equals("TRIAGED") && edit.closeResource()) {
            if (ticket.resourceId() == null) throw invalid("A resource is required for a closure.");
            if (reservations.hasActiveTicketOutage(actor.tenant(), id)) throw conflict("This ticket already has an active outage.");
            UUID closure = reservations.openOutage(actor.tenant(), actor.member(), ticket.resourceId(), id, null, null, ticket.category());
            desk.recordClosureActivity(actor.tenant(), actor.member(), desk.lock(actor.tenant(), updated.id()),
                    "TICKET_OUTAGE_ACTIVATED", "Outage activated: " + ticket.category(), closure);
        }
        activity.audit(actor, "TICKET_" + edit.state(), "TICKET", id, ticket.campusId(), ticket.category());
        if (!actor.member().equals(ticket.reporterId())) {
            activity.notify(actor, ticket.reporterId(), ticket.category() + " · " + edit.state().toLowerCase().replace('_', ' '));
        }
        if (edit.state().equals("ASSIGNED") && !assignee.equals(ticket.reporterId())) {
            activity.notify(actor, assignee, "Maintenance assigned · " + ticket.category());
        }
    }

    private void log(WorkspaceAccess actor, UUID ticket, String before, String after, String notes) {
        db.sql("""
                insert into ticket_events(tenant_id,ticket_id,actor_id,from_state,to_state,notes)
                values (?,?,?,?::ticket_state,?::ticket_state,?)
                """).params(actor.tenant(), ticket, actor.member(), before, after, notes).update();
    }
}
