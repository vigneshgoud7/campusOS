package org.campusos.application;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.campusos.audit.AdminAudit;
import org.campusos.authorization.*;
import org.campusos.identity.InstitutionAccess;
import org.campusos.identity.MemberDirectory;
import org.campusos.organization.OrganizationDirectory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/v1/admin")
class AdminController {
    record Directory(boolean institutionWide, UUID actorId,List<OrganizationDirectory.Unit> units,
                     List<MemberDirectory.Member> members,List<ScopedRoles.Grant> grants,List<ScopedRoles.Option> roles) {}

    private final TransactionTemplate transactions;
    private final JdbcClient db;
    private final InstitutionAccess identity;
    private final ScopedRoles roles;
    private final OrganizationDirectory units;
    private final MemberDirectory members;
    private final AdminAudit audit;
    private final Academics academics;
    private final CollegeImports imports;
    AdminController(TransactionTemplate transactions,JdbcClient db,InstitutionAccess identity,ScopedRoles roles,
                    OrganizationDirectory units,MemberDirectory members,AdminAudit audit, Academics academics, CollegeImports imports) {
        this.imports=imports;
        this.academics=academics;
        this.transactions=transactions; this.db=db; this.identity=identity; this.roles=roles;
        this.units=units; this.members=members; this.audit=audit;
    }

    private <T> T authorized(OidcUser user,HttpSession session,UUID tenant,boolean write,Function<AdminAuthority,T> operation) {
        var identityRoles=user.getIdToken().getClaimAsStringList("campusos_identity_roles");
        if (identityRoles==null || !identityRoles.contains("campusos-privileged")) throw AdminAuthority.denied();
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!tenant.equals(session.getAttribute("activeInstitution")))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Institution selection changed");
            return transactions.execute(tx -> {
                // Serialize infrequent administration commands, including changes to the caller's own authority.
                if (write) db.sql("select pg_advisory_xact_lock(hashtextextended(?,5))").param(tenant.toString()).query((rs,n)->true).single();
                UUID member=identity.bind(user.getIssuer().toString(),user.getSubject(),tenant);
                return operation.apply(roles.authority(tenant,member));
            });
        }
    }

    @GetMapping
    Directory directory(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return authorized(user,session,tenant,false,a -> {
            var org=units.list(a);
            var people=members.list(a);
            return new Directory(a.institutionWide(),a.member(),org,people,
                    roles.list(a,people.stream().map(MemberDirectory.Member::id).toList(),
                            org.stream().map(OrganizationDirectory.Unit::id).toList()),roles.options(a));
        });
    }

    @PostMapping({"/units","/units/{id}"})
    UUID unit(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
              @PathVariable(required=false) UUID id,@RequestBody OrganizationDirectory.UnitEdit edit) {
        return authorized(user,session,tenant,true,a -> {
            UUID result=units.save(a,id,edit);
            audit.record(tenant,a.member(),id==null?"UNIT_CREATED":"UNIT_UPDATED",edit.kind().name(),result,edit);
            return result;
        });
    }

    @PostMapping({"/members","/members/{id}"})
    UUID member(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                @PathVariable(required=false) UUID id,@RequestBody MemberDirectory.MemberEdit edit) {
        return authorized(user,session,tenant,true,a -> {
            a.requireScope(null);
            if (id!=null && roles.protectedMember(tenant,id)) throw AdminAuthority.denied();
            if (edit.homeCampusId()!=null) units.get(a,OrganizationDirectory.Kind.CAMPUS,edit.homeCampusId());
            UUID result=members.save(a,user.getIssuer().toString(),id,edit);
            audit.record(tenant,a.member(),id==null?"MEMBER_ADDED":"MEMBER_UPDATED","MEMBERSHIP",result,
                    Map.of("status",edit.status(),"displayName",edit.displayName(),"validUntil",String.valueOf(edit.validUntil())));
            return result;
        });
    }

    private UUID campus(AdminAuthority a,String kind,UUID id) {
        if ("INSTITUTION".equals(kind) && id==null) { a.requireScope(null); return null; }
        if (kind==null || id==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose a scope");
        OrganizationDirectory.Kind unitKind;
        try { unitKind=OrganizationDirectory.Kind.valueOf(kind); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown scope"); }
        return units.get(a,unitKind,id).campusId();
    }

    @PostMapping("/grants")
    UUID grant(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
               @RequestBody ScopedRoles.GrantEdit edit) {
        return authorized(user,session,tenant,true,a -> {
            var target=members.get(a,edit.membershipId());
            if (!target.status().equals("ACTIVE")) throw new ResponseStatusException(HttpStatus.CONFLICT,"Activate the membership first");
            UUID scope=campus(a,edit.scopeKind(),edit.scopeId());
            if (!java.util.Objects.equals(target.homeCampusId(), scope)) {
                a.requireDuration(null, edit.validUntil());
            }
            UUID id=roles.issue(a,edit,scope,target.validUntil());
            audit.record(tenant,a.member(),"GRANT_ISSUED","ROLE_GRANT",id,edit);
            return id;
        });
    }

    @DeleteMapping("/grants/{id}")
    void revoke(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        authorized(user,session,tenant,true,a -> {
            var grant=roles.get(tenant,id);
            var target = members.get(a, grant.membershipId());
            UUID scope = campus(a, grant.scopeKind(), grant.scopeId());
            if (!java.util.Objects.equals(target.homeCampusId(), scope)) a.requireScope(null);
            roles.revoke(a,grant,scope);
            audit.record(tenant,a.member(),"GRANT_REVOKED","ROLE_GRANT",id,grant);
            return id;
        });
    }

    @PostMapping("/imports/preview")
    CollegeImports.ImportResult previewImport(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestBody CollegeImports.ImportRequest request) {
        return authorized(user,session,tenant,false,a->imports.process(a,user,request,false));
    }

    @PostMapping("/imports")
    CollegeImports.ImportResult confirmImport(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestBody CollegeImports.ImportRequest request) {
        return authorized(user,session,tenant,true,a->imports.process(a,user,request,true));
    }

    @GetMapping("/imports")
    List<CollegeImports.ImportStatus> importHistory(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant) {
        return authorized(user,session,tenant,false,imports::history);
    }

    @DeleteMapping("/imports/{id}")
    UUID cancelImport(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return authorized(user,session,tenant,true,a->imports.cancel(a,id));
    }

    @GetMapping("/academics/{department}")
    Academics.AcademicPlan academicPlan(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID department) {
        return authorized(user,session,tenant,false,a -> academics.read(a,department));
    }

    @PostMapping("/academics/{department}/settings")
    UUID configureAcademic(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID department,
            @RequestBody Academics.DepartmentSettings edit) {
        return authorized(user,session,tenant,true,a -> {
            UUID id = academics.configure(a,department,edit);
            audit.record(tenant,a.member(),"ACADEMIC_SETTINGS_UPDATED","DEPARTMENT",id,Map.of("department",department,"edit",edit));
            return id;
        });
    }

    @PostMapping("/academics/{department}/units")
    UUID saveAcademic(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID department,
            @RequestBody Academics.AcademicUnit edit) {
        return authorized(user,session,tenant,true,a -> {
            UUID id = academics.save(a,department,edit);
            audit.record(tenant,a.member(),"ACADEMIC_UNITS_UPDATED","ACADEMIC_UNIT",id,Map.of("department",department,"edit",edit));
            return id;
        });
    }

    @PostMapping("/academics/{department}/enrolments")
    UUID enrolAcademic(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID department,
            @RequestBody Academics.Enrolment edit) {
        return authorized(user,session,tenant,true,a -> {
            UUID id = academics.enrol(a,department,edit);
            audit.record(tenant,a.member(),"ACADEMIC_ENROLMENTS_UPDATED","MEMBERSHIP",id,Map.of("department",department,"edit",edit));
            return id;
        });
    }

    @PostMapping("/academics/{department}/routes")
    UUID routeAcademic(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @PathVariable UUID department,
            @RequestBody Academics.AcademicRoute edit) {
        return authorized(user,session,tenant,true,a -> {
            UUID id = academics.route(a,department,edit);
            audit.record(tenant,a.member(),"ACADEMIC_ROUTES_UPDATED","RESOURCE",id,Map.of("department",department,"edit",edit));
            return id;
        });
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    org.springframework.http.ProblemDetail conflict() {
        return org.springframework.http.ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,"A conflicting record exists or a referenced unit changed");
    }
}
