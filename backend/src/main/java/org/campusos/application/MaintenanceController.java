package org.campusos.application;

import jakarta.servlet.http.HttpSession;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.campusos.authorization.AdminAuthority;
import org.campusos.authorization.ScopedRoles;
import org.campusos.maintenance.MaintenanceDesk;
import org.campusos.reservation.ReservationDesk;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/tickets")
class MaintenanceController {
    record TicketItem(MaintenanceDesk.TicketView ticket, boolean canDispatch, boolean canManageOutage,
                      List<ScopedRoles.Technician> technicians) {}
    record Board(boolean dispatcher, List<TicketItem> tickets) {}
    record OutageEdit(Long expectedVersion, OffsetDateTime start, OffsetDateTime end, String reason) {}
    record RestoreEdit(Long expectedVersion, String notes) {}

    private final TenantCommand command;
    private final ScopedRoles roles;
    private final MaintenanceDesk desk;
    private final ReservationDesk reservations;

    MaintenanceController(TenantCommand command, ScopedRoles roles, MaintenanceDesk desk, ReservationDesk reservations) {
        this.command = command;
        this.roles = roles;
        this.desk = desk;
        this.reservations = reservations;
    }

    private static boolean privileged(OidcUser user) {
        var claims = user.getIdToken().getClaimAsStringList("campusos_identity_roles");
        return claims != null && claims.contains("campusos-privileged");
    }

    @GetMapping
    Board list(@AuthenticationPrincipal OidcUser user, HttpSession session, @RequestHeader("X-Institution-Id") UUID tenant) {
        return command.run(user, session, tenant, actor -> {
            var auth = roles.maintenanceAuthority(tenant, actor, privileged(user));
            var visible = desk.listVisible(tenant, actor, auth.institutionWide(),
                    auth.dispatchCampuses(), auth.managedCampuses(), auth.managedDepartments(), auth.managedLabs());
            var techCache = new java.util.HashMap<String, List<ScopedRoles.Technician>>();
            var items = visible.stream().map(t -> {
                boolean dispatch = auth.canDispatch(t.campusId());
                boolean outage = t.resourceId() != null && auth.canManageOutage(t.campusId(), t.departmentId(), t.laboratoryId());
                List<ScopedRoles.Technician> techs = dispatch
                        ? techCache.computeIfAbsent(t.campusId() + ":" + t.laboratoryId(),
                                k -> roles.technicians(tenant, t.campusId(), t.laboratoryId()))
                        : List.of();
                return new TicketItem(t, dispatch, outage, techs);
            }).toList();
            boolean isDispatcher = auth.institutionWide() || !auth.dispatchCampuses().isEmpty();
            return new Board(isDispatcher, items);
        });
    }

    @GetMapping("/{id}")
    TicketItem detail(@AuthenticationPrincipal OidcUser user, HttpSession session,
                      @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id) {
        return command.run(user, session, tenant, actor -> {
            var t = desk.get(tenant, actor, id);
            var auth = roles.maintenanceAuthority(tenant, actor, privileged(user));
            boolean dispatch = auth.canDispatch(t.campusId());
            boolean outage = t.resourceId() != null && auth.canManageOutage(t.campusId(), t.departmentId(), t.laboratoryId());
            if (!t.owned() && !t.assigned() && !dispatch && !outage) {
                throw AdminAuthority.denied();
            }
            List<ScopedRoles.Technician> techs = dispatch
                    ? roles.technicians(tenant, t.campusId(), t.laboratoryId())
                    : List.of();
            return new TicketItem(t, dispatch, outage, techs);
        });
    }

    @PostMapping
    ResponseEntity<MaintenanceDesk.TicketView> create(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                                      @RequestHeader("X-Institution-Id") UUID tenant,
                                                      @RequestBody MaintenanceDesk.TicketCreate body) {
        var created = command.run(user, session, tenant, actor -> desk.create(tenant, actor, body));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PostMapping("/{id}/transitions")
    MaintenanceDesk.TicketView transition(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                          @RequestHeader("X-Institution-Id") UUID tenant,
                                          @PathVariable UUID id,
                                          @RequestBody MaintenanceDesk.TicketTransition edit) {
        return command.run(user, session, tenant, actor -> {
            if (edit == null || edit.action() == null || edit.action().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a ticket action");
            }
            var locked = desk.lock(tenant, id);
            var auth = roles.maintenanceAuthority(tenant, actor, privileged(user));
            String action = edit.action().strip();
            switch (action) {
                case "TRIAGE", "CLOSE", "REOPEN", "ESCALATE", "CANCEL" -> {
                    if (!auth.canDispatch(locked.campusId())) throw AdminAuthority.denied();
                    if (("CLOSE".equals(action) || "CANCEL".equals(action)) && reservations.hasActiveTicketOutage(tenant, id)) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "Restore active resource outages before closing or cancelling this ticket");
                    }
                }
                case "ASSIGN" -> {
                    if (!auth.canDispatch(locked.campusId())) throw AdminAuthority.denied();
                    if (edit.assigneeId() == null || !roles.isTechnician(tenant, locked.campusId(), locked.laboratoryId(), edit.assigneeId())) {
                        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Choose an active technician in this campus or laboratory scope");
                    }
                }
                case "START", "RESOLVE" -> {
                    if (!actor.equals(locked.assigneeId())
                            || !roles.isTechnician(tenant, locked.campusId(), locked.laboratoryId(), actor)) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned technician can update this ticket");
                    }
                }
                default -> throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown ticket action: " + action);
            }
            return desk.transition(tenant, actor, locked, edit);
        });
    }

    @PostMapping("/{id}/outage")
    MaintenanceDesk.TicketView activateOutage(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                              @RequestHeader("X-Institution-Id") UUID tenant,
                                              @PathVariable UUID id,
                                              @RequestBody OutageEdit edit) {
        return command.run(user, session, tenant, actor -> {
            if (edit == null || edit.expectedVersion() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply ticket version");
            }
            var locked = desk.lock(tenant, id);
            if (locked.version() != edit.expectedVersion()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Ticket changed; refresh before activating an outage");
            }
            if (locked.resourceId() == null) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Only resource-linked tickets can close a resource");
            }
            if (List.of("CLOSED", "CANCELLED").contains(locked.state())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Closed or cancelled tickets cannot activate an outage");
            }
            var auth = roles.maintenanceAuthority(tenant, actor, privileged(user));
            if (!auth.canManageOutage(locked.campusId(), locked.departmentId(), locked.laboratoryId())) {
                throw AdminAuthority.denied();
            }
            UUID closureId = reservations.openOutage(tenant, actor, locked.resourceId(), id, edit.start(), edit.end(), edit.reason());
            return desk.recordClosureActivity(tenant, actor, locked, "TICKET_OUTAGE_ACTIVATED",
                    "Outage activated: " + edit.reason().strip(), closureId);
        });
    }

    @PostMapping("/{id}/restore")
    MaintenanceDesk.TicketView restoreOutage(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                             @RequestHeader("X-Institution-Id") UUID tenant,
                                             @PathVariable UUID id,
                                             @RequestBody RestoreEdit edit) {
        return command.run(user, session, tenant, actor -> {
            if (edit == null || edit.expectedVersion() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply ticket version");
            }
            var locked = desk.lock(tenant, id);
            if (locked.version() != edit.expectedVersion()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Ticket changed; refresh before restoring availability");
            }
            var auth = roles.maintenanceAuthority(tenant, actor, privileged(user));
            if (!auth.canManageOutage(locked.campusId(), locked.departmentId(), locked.laboratoryId())) {
                throw AdminAuthority.denied();
            }
            int restored = reservations.restoreTicketOutages(tenant, actor, id);
            if (restored == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "No active outage to restore on this ticket");
            }
            String note = edit.notes() == null || edit.notes().isBlank()
                    ? "Resource availability restored"
                    : "Availability restored: " + edit.notes().strip();
            return desk.recordClosureActivity(tenant, actor, locked, "TICKET_OUTAGE_RESTORED", note, locked.resourceId());
        });
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    org.springframework.http.ProblemDetail conflict() {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "A conflicting ticket or resource closure exists");
    }
}
