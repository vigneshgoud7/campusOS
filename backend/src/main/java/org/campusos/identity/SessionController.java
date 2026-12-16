package org.campusos.identity;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/v1")
class SessionController {
    private static final String TENANT = "activeInstitution";
    private final InstitutionAccess access;

    SessionController(InstitutionAccess access) {
        this.access = access;
    }

    record Me(UUID userId, List<InstitutionAccess.Institution> institutions, UUID activeInstitutionId) {}
    record Selection(UUID institutionId, UUID expectedActiveInstitutionId) {}
    record Token(String token) {}

    @GetMapping("/csrf")
    Token csrf(@io.swagger.v3.oas.annotations.Parameter(hidden = true) CsrfToken csrf) {
        return new Token(csrf.getToken());
    }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal OidcUser user, HttpSession session) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var account = access.account(user.getIssuer().toString(), user.getSubject());
            UUID selected = (UUID) session.getAttribute(TENANT);
            if (account.institutions().stream().noneMatch(i -> i.id().equals(selected))) {
                session.removeAttribute(TENANT);
                return new Me(account.id(), account.institutions(), null);
            }
            return new Me(account.id(), account.institutions(), selected);
        }
    }

    @PostMapping("/me/active-institution")
    Me select(@AuthenticationPrincipal OidcUser user, HttpSession session, @RequestBody Selection selection) {
        if (selection.institutionId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an institution");
        synchronized (WebUtils.getSessionMutex(session)) {
            var account = access.account(user.getIssuer().toString(), user.getSubject());
            account.requireMembership(selection.institutionId());
            requireCurrent(session, selection.expectedActiveInstitutionId());
            session.setAttribute(TENANT, selection.institutionId());
            return new Me(account.id(), account.institutions(), selection.institutionId());
        }
    }

    @GetMapping("/workspace")
    InstitutionAccess.Workspace workspace(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID expected) {
        synchronized (WebUtils.getSessionMutex(session)) {
            requireCurrent(session, expected);
            return access.workspace(user.getIssuer().toString(), user.getSubject(), expected);
        }
    }

    private static void requireCurrent(HttpSession session, UUID expected) {
        if (!Objects.equals(session.getAttribute(TENANT), expected)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Institution selection changed. Refresh your workspace.");
        }
    }
}
