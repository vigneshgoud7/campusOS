package org.campusos.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import jakarta.servlet.http.HttpSession;
import org.campusos.authorization.AdminAuthority;
import org.campusos.authorization.ScopedRoles;
import org.campusos.reservation.ReservationDesk;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@RestController
@RequestMapping("/api/v1")
class ReservationController {
    record PolicyEdit(Long expectedVersion, ReservationDesk.Rules rules) {}
    record Action(Long expectedVersion,String action) {}
    private final TenantCommand command;
    private final ScopedRoles roles;
    private final ReservationDesk desk;
    ReservationController(TenantCommand command,ScopedRoles roles,ReservationDesk desk) {
        this.command=command;
        this.roles=roles;
        this.desk=desk;
    }
    private static boolean privileged(OidcUser user) {
        var claims=user.getIdToken().getClaimAsStringList("campusos_identity_roles");
        return claims!=null && claims.contains("campusos-privileged");
    }
    @GetMapping("/resources")
    List<ReservationDesk.Resource> resources(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestParam(required=false) String q) {
        return command.run(user,session,tenant,actor->desk.catalog(tenant,actor,privileged(user),q));
    }
    @PostMapping("/resources")
    UUID create(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                @RequestBody ReservationDesk.ResourceEdit edit) {
        return command.run(user,session,tenant,actor->{
            if (!privileged(user) || edit.campusId()==null) throw AdminAuthority.denied();
            roles.authority(tenant,actor).requireScope(edit.campusId());
            return desk.create(tenant,actor,edit);
        });
    }
    @PostMapping("/resources/{id}/policies")
    void policy(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                @PathVariable UUID id,@RequestBody PolicyEdit edit) {
        command.run(user,session,tenant,actor->{
            desk.requireManager(tenant,actor,privileged(user),id);
            if(edit.expectedVersion()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Supply resource version");
            desk.policy(tenant,actor,id,edit.expectedVersion(),edit.rules());
            return id;
        });
    }
    @GetMapping("/resources/{id}/availability")
    List<ReservationDesk.Busy> calendar(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                @PathVariable UUID id,@RequestParam OffsetDateTime from,@RequestParam OffsetDateTime until) {
        return command.run(user,session,tenant,actor->desk.calendar(tenant,id,from,until));
    }
    @PostMapping("/resources/{id}/outages")
    UUID outage(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                @PathVariable UUID id,@RequestBody ReservationDesk.Closure outage) {
        return command.run(user,session,tenant,actor->{
            desk.requireManager(tenant,actor,privileged(user),id);
            return desk.close(tenant,actor,id,outage);
        });
    }
    @GetMapping("/reservations")
    List<ReservationDesk.Booking> bookings(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return command.run(user,session,tenant,actor->desk.bookings(tenant,actor,privileged(user)));
    }
    @PostMapping({"/reservations/{id}/actions","/reservations/{id}/cancel"})
    void act(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
             @PathVariable UUID id,@RequestBody Action edit,jakarta.servlet.http.HttpServletRequest http) {
        command.run(user,session,tenant,actor->{
            if(edit.expectedVersion()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Supply reservation version");
            String action=http.getRequestURI().endsWith("/cancel")?"CANCEL":edit.action();
            if(action==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Supply a reservation action");
            desk.transition(tenant,actor,privileged(user),id,edit.expectedVersion(),action);
            return id;
        });
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    org.springframework.http.ProblemDetail integrity() {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The selected resource hierarchy or booking interval is inconsistent");
    }
}
