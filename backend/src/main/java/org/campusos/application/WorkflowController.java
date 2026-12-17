package org.campusos.application;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.campusos.audit.AdminAudit;
import org.campusos.authorization.AdminAuthority;
import org.campusos.authorization.ScopedRoles;
import org.campusos.identity.InstitutionAccess;
import org.campusos.organization.OrganizationDirectory;
import org.campusos.workflow.WorkflowDesk;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class WorkflowController {
    record Catalog(boolean publisher, List<WorkflowDesk.Definition> workflows) {}
    record DraftEdit(String name, UUID departmentId, JsonNode graph, Long expectedVersion) {}
    record PublishEdit(JsonNode graph, Long expectedVersion) {}

    private final TransactionTemplate transactions;
    private final InstitutionAccess identity;
    private final ScopedRoles roles;
    private final OrganizationDirectory units;
    private final WorkflowDesk desk;
    private final AdminAudit audit;

    WorkflowController(TransactionTemplate transactions, InstitutionAccess identity, ScopedRoles roles,
                       OrganizationDirectory units, WorkflowDesk desk, AdminAudit audit) {
        this.transactions = transactions;
        this.identity = identity;
        this.roles = roles;
        this.units = units;
        this.desk = desk;
        this.audit = audit;
    }

    private <T> T inTenant(OidcUser user, HttpSession session, UUID tenant, Function<UUID, T> operation) {
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!tenant.equals(session.getAttribute("activeInstitution")))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Institution selection changed");
            return transactions.execute(tx -> operation.apply(identity.bind(user.getIssuer().toString(), user.getSubject(), tenant)));
        }
    }

    private AdminAuthority publisher(OidcUser user, UUID tenant, UUID member, UUID departmentId) {
        if (!privileged(user)) throw AdminAuthority.denied();
        var authority = roles.authority(tenant, member);
        if (departmentId != null)
            authority.requireScope(units.get(authority, OrganizationDirectory.Kind.DEPARTMENT, departmentId).campusId());
        else authority.requireScope(null);
        return authority;
    }

    private boolean privileged(OidcUser user) {
        var claims = user.getIdToken().getClaimAsStringList("campusos_identity_roles");
        return claims != null && claims.contains("campusos-privileged");
    }

    private boolean institutionPublisher(OidcUser user, UUID tenant, UUID member) {
        return privileged(user) && roles.findAuthority(tenant, member).map(AdminAuthority::institutionWide).orElse(false);
    }

    private WorkflowDesk.ReviewerLookup reviewers(UUID tenant) {
        return (role, kind, departmentId, clubId, requester, candidate) -> {
            UUID scopeId = switch (kind == null ? "" : kind) {
                case "INSTITUTION" -> null;
                case "DEPARTMENT" -> departmentId;
                case "CLUB" -> clubId;
                case "CAMPUS" -> departmentId == null ? null : units.campusOfDepartment(tenant, departmentId);
                default -> departmentId;
            };
            return roles.reviewer(tenant, requester, role, kind, scopeId, candidate);
        };
    }

    private UUID departmentOf(UUID tenant, UUID definitionId) {
        return desk.list(tenant, true).stream().filter(item -> item.id().equals(definitionId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)).departmentId();
    }

    @GetMapping("/workflows")
    Catalog workflows(@AuthenticationPrincipal OidcUser user, HttpSession session, @RequestHeader("X-Institution-Id") UUID tenant) {
        return inTenant(user, session, tenant, member -> {
            var authority = privileged(user) ? roles.findAuthority(tenant, member) : java.util.Optional.<AdminAuthority>empty();
            if (authority.isEmpty()) return new Catalog(false, desk.list(tenant, false));
            var actor = authority.get();
            var departments = units.list(actor).stream().filter(unit -> unit.kind() == OrganizationDirectory.Kind.DEPARTMENT)
                    .map(OrganizationDirectory.Unit::id).collect(java.util.stream.Collectors.toSet());
            var visible = desk.list(tenant, true).stream().map(d -> actor.institutionWide() || departments.contains(d.departmentId())
                    ? d : new WorkflowDesk.Definition(d.id(), d.name(), d.departmentId(), d.version(), d.published(), null))
                    .filter(d -> d.published() != null || d.draftGraph() != null).toList();
            return new Catalog(true, visible);
        });
    }

    @PostMapping("/workflows")
    UUID create(@AuthenticationPrincipal OidcUser user, HttpSession session, @RequestHeader("X-Institution-Id") UUID tenant,
                @RequestBody DraftEdit edit) {
        return inTenant(user, session, tenant, member -> {
            var actor = publisher(user, tenant, member, edit.departmentId());
            UUID id = desk.create(tenant, edit.name(), edit.departmentId());
            audit.record(tenant, actor.member(), "WORKFLOW_CREATED", "WORKFLOW", id, edit.name());
            return id;
        });
    }

    @PostMapping("/workflows/{id}/draft")
    void draft(@AuthenticationPrincipal OidcUser user, HttpSession session, @RequestHeader("X-Institution-Id") UUID tenant,
               @PathVariable UUID id, @RequestBody DraftEdit edit) {
        inTenant(user, session, tenant, member -> {
            publisher(user, tenant, member, departmentOf(tenant, id));
            if (edit.expectedVersion() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply the draft version");
            desk.saveDraft(tenant, id, edit.expectedVersion(), edit.graph());
            return id;
        });
    }

    @PostMapping("/workflows/{id}/publish")
    WorkflowDesk.Publication publish(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                     @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id,
                                     @RequestBody PublishEdit edit) {
        return inTenant(user, session, tenant, member -> {
            var actor = publisher(user, tenant, member, departmentOf(tenant, id));
            if (edit.expectedVersion() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply the draft version");
            var publication = desk.publishGraph(tenant, member, id, edit.expectedVersion(), edit.graph());
            audit.record(tenant, actor.member(), "WORKFLOW_PUBLISHED", "WORKFLOW_VERSION", publication.id(), publication);
            return publication;
        });
    }

    @GetMapping("/requests")
    List<WorkflowDesk.RequestView> requests(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                            @RequestHeader("X-Institution-Id") UUID tenant) {
        return inTenant(user, session, tenant, member -> desk.mine(tenant, member));
    }

    @GetMapping("/requests/{id}")
    WorkflowDesk.RequestView request(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                     @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id) {
        return inTenant(user, session, tenant, member ->
                desk.detail(tenant, member, id, institutionPublisher(user, tenant, member)));
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    WorkflowDesk.RequestView submit(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                    @RequestHeader("X-Institution-Id") UUID tenant, @RequestBody WorkflowDesk.Submission body) {
        return inTenant(user, session, tenant, member -> desk.submit(tenant, member, body, reviewers(tenant)));
    }

    @PostMapping("/requests/{id}/resubmissions")
    WorkflowDesk.RequestView resubmit(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                      @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id,
                                      @RequestBody WorkflowDesk.Submission body) {
        return inTenant(user, session, tenant, member -> desk.resubmit(tenant, member, id, body, reviewers(tenant)));
    }

    @GetMapping("/tasks")
    List<WorkflowDesk.TaskView> tasks(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                      @RequestHeader("X-Institution-Id") UUID tenant) {
        return inTenant(user, session, tenant, member -> desk.inbox(tenant, member, institutionPublisher(user, tenant, member)));
    }

    @PostMapping("/tasks/waiting/{id}/assign")
    void assign(@AuthenticationPrincipal OidcUser user, HttpSession session,
                @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id) {
        inTenant(user, session, tenant, member -> {
            publisher(user, tenant, member, null);
            desk.assignWaiting(tenant, id, reviewers(tenant));
            audit.record(tenant, member, "REVIEW_ASSIGNED", "NODE_EXECUTION", id, id);
            return id;
        });
    }

    @PostMapping("/tasks/{id}/decisions")
    WorkflowDesk.RequestView decide(@AuthenticationPrincipal OidcUser user, HttpSession session,
                                    @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID id,
                                    @RequestBody WorkflowDesk.DecisionEdit edit) {
        return inTenant(user, session, tenant, member -> desk.decide(tenant, member, id, edit, reviewers(tenant)));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    org.springframework.http.ProblemDetail conflict() {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "A conflicting workflow command exists");
    }
}
