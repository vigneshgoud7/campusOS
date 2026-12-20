package org.campusos.authorization;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ScopedRoles {
    public enum Role {
        CAMPUS_ADMIN(true,"CAMPUS"), HOD(true,"DEPARTMENT"), AUDITOR(true,"INSTITUTION","CAMPUS"),
        FACULTY(false,"INSTITUTION","CAMPUS","DEPARTMENT"), STUDENT(false,"INSTITUTION","CAMPUS","DEPARTMENT"),
        CLUB_ORGANIZER(false,"CLUB"), RESOURCE_MANAGER(false,"CAMPUS","DEPARTMENT","LABORATORY"),
        FACILITIES_DISPATCHER(false,"CAMPUS"), TECHNICIAN(false,"CAMPUS","LABORATORY");
        final boolean senior;
        final List<String> kinds;
        Role(boolean senior,String... kinds) { this.senior=senior; this.kinds=List.of(kinds); }
    }
    public record Option(String code,List<String> kinds) {}
    public record GrantEdit(UUID membershipId, Role role, String scopeKind, UUID scopeId, OffsetDateTime validUntil) {}
    public record Grant(UUID id,UUID membershipId,String roleCode,String scopeKind,UUID scopeId,OffsetDateTime validUntil) {}
    private static final String CURRENT = " revoked_at is null and valid_from<=now() and (valid_until is null or valid_until>now()) ";
    private static final String SCOPE_ID = "coalesce(campus_id,department_id,club_id,laboratory_id)";
    private static final String SELECT = """
            select id,membership_id,role_code,case when campus_id is not null then 'CAMPUS'
            when department_id is not null then 'DEPARTMENT' when club_id is not null then 'CLUB'
            when laboratory_id is not null then 'LABORATORY' else 'INSTITUTION' end scope_kind,
            """ + SCOPE_ID + " as scope_id,valid_until from role_grants where tenant_id=:tenant and " + CURRENT;
    private final JdbcClient db;
    public ScopedRoles(JdbcClient db) { this.db=db; }

    public java.util.Optional<AdminAuthority> findAuthority(UUID tenant,UUID member) {
        var rights=db.sql("""
                select g.campus_id,least(g.valid_until,m.valid_until) as until
                from role_grants g join memberships m on (m.tenant_id,m.id)=(g.tenant_id,g.membership_id)
                join role_permissions rp on rp.role_id=g.role_id join permissions p on p.id=rp.permission_id
                where g.tenant_id=? and m.id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                and num_nonnulls(g.department_id,g.club_id,g.laboratory_id)=0
                and ((p.code='ADMIN_INSTITUTION' and g.campus_id is null) or (p.code='ADMIN_CAMPUS' and g.campus_id is not null))
                """).params(tenant,member).query(AdminAuthority.Delegation.class).list();
        return rights.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(new AdminAuthority(tenant,member,rights));
    }
    public AdminAuthority authority(UUID tenant,UUID member) {
        return findAuthority(tenant,member).orElseThrow(AdminAuthority::denied);
    }
    public record Technician(UUID id, String displayName) {}
    public record MaintenanceAuthority(boolean institutionWide, List<UUID> dispatchCampuses,
                                       List<UUID> managedCampuses, List<UUID> managedDepartments, List<UUID> managedLabs) {
        public boolean canDispatch(UUID campusId) {
            return institutionWide || dispatchCampuses.contains(campusId);
        }
        public boolean canManageOutage(UUID campusId, UUID departmentId, UUID labId) {
            return canDispatch(campusId)
                    || managedCampuses.contains(campusId)
                    || (departmentId != null && managedDepartments.contains(departmentId))
                    || (labId != null && managedLabs.contains(labId));
        }
    }

    public MaintenanceAuthority maintenanceAuthority(UUID tenant, UUID member, boolean privileged) {
        record GrantRow(String roleCode, UUID campusId, UUID departmentId, UUID laboratoryId) {}
        var rows = db.sql("""
                select g.role_code, g.campus_id, g.department_id, g.laboratory_id
                from role_grants g join memberships m on (m.tenant_id,m.id)=(g.tenant_id,g.membership_id)
                where g.tenant_id=? and m.id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                and (
                    (? and g.role_code='INSTITUTION_ADMIN' and num_nonnulls(g.campus_id,g.department_id,g.club_id,g.laboratory_id)=0)
                    or (? and g.role_code='CAMPUS_ADMIN' and g.campus_id is not null)
                    or (g.role_code in ('FACILITIES_DISPATCHER','RESOURCE_MANAGER'))
                )
                """).params(tenant, member, privileged, privileged).query(GrantRow.class).list();
        boolean inst = rows.stream().anyMatch(r -> "INSTITUTION_ADMIN".equals(r.roleCode()));
        var dispatchCampuses = rows.stream()
                .filter(r -> "FACILITIES_DISPATCHER".equals(r.roleCode()) || "CAMPUS_ADMIN".equals(r.roleCode()))
                .map(GrantRow::campusId).filter(java.util.Objects::nonNull).distinct().toList();
        var managedCampuses = rows.stream()
                .filter(r -> "RESOURCE_MANAGER".equals(r.roleCode()) && r.campusId() != null)
                .map(GrantRow::campusId).distinct().toList();
        var managedDepartments = rows.stream()
                .filter(r -> "RESOURCE_MANAGER".equals(r.roleCode()) && r.departmentId() != null)
                .map(GrantRow::departmentId).distinct().toList();
        var managedLabs = rows.stream()
                .filter(r -> "RESOURCE_MANAGER".equals(r.roleCode()) && r.laboratoryId() != null)
                .map(GrantRow::laboratoryId).distinct().toList();
        return new MaintenanceAuthority(inst, dispatchCampuses, managedCampuses, managedDepartments, managedLabs);
    }

    public List<Technician> technicians(UUID tenant, UUID campusId, UUID laboratoryId) {
        return db.sql("""
                select distinct m.id, m.display_name from memberships m
                join role_grants g on (g.tenant_id,g.membership_id)=(m.tenant_id,m.id)
                where m.tenant_id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                and g.role_code='TECHNICIAN'
                and (g.campus_id=? or (?::uuid is not null and g.laboratory_id=?))
                order by m.display_name, m.id
                """).params(tenant, campusId, laboratoryId, laboratoryId).query(Technician.class).list();
    }

    public boolean isTechnician(UUID tenant, UUID campusId, UUID laboratoryId, UUID member) {
        return db.sql("""
                select exists(select from memberships m
                join role_grants g on (g.tenant_id,g.membership_id)=(m.tenant_id,m.id)
                where m.tenant_id=? and m.id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                and g.role_code='TECHNICIAN'
                and (g.campus_id=? or (?::uuid is not null and g.laboratory_id=?)))
                """).params(tenant, member, campusId, laboratoryId, laboratoryId).query(Boolean.class).single();
    }

    public UUID reviewer(UUID tenant,UUID requester,String role,String scopeKind,UUID scopeId,UUID candidate) {
        var matches=db.sql("""
                select m.id from memberships m join role_grants g on (g.tenant_id,g.membership_id)=(m.tenant_id,m.id)
                where m.tenant_id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                and g.role_code=? and m.id<>? and (?::uuid is null or m.id=?) and (
                    (?='INSTITUTION' and num_nonnulls(g.campus_id,g.department_id,g.club_id,g.laboratory_id)=0) or
                    (?='CAMPUS' and g.campus_id=?) or (?='DEPARTMENT' and g.department_id=?) or
                    (?='CLUB' and g.club_id=?) or (?='LABORATORY' and g.laboratory_id=?))
                order by m.id
                """).params(tenant,role,requester,candidate,candidate,scopeKind,scopeKind,scopeId,scopeKind,scopeId,scopeKind,scopeId,scopeKind,scopeId)
                .query(UUID.class).list();
        return matches.isEmpty() ? null : matches.getFirst();
    }
    public List<Option> options(AdminAuthority actor) {
        return java.util.Arrays.stream(Role.values()).filter(r -> actor.institutionWide() || !r.senior)
                .map(r -> new Option(r.name(),r.kinds.stream().filter(k -> actor.institutionWide() || !k.equals("INSTITUTION")).toList())).toList();
    }
    public List<Grant> list(AdminAuthority actor,List<UUID> members,List<UUID> scopes) {
        if (actor.institutionWide()) return db.sql(SELECT+" order by role_code,id").param("tenant",actor.tenant()).query(Grant.class).list();
        if (members.isEmpty() || scopes.isEmpty()) return List.of();
        return db.sql(SELECT+" and membership_id in (:members) and "+SCOPE_ID+" in (:scopes) order by role_code,id")
                .param("tenant",actor.tenant()).param("members",members).param("scopes",scopes).query(Grant.class).list();
    }
    public boolean protectedMember(UUID tenant,UUID member) {
        return db.sql("""
                select exists(select from role_grants where tenant_id=? and membership_id=? and role_code='INSTITUTION_ADMIN'
                and revoked_at is null and (valid_until is null or valid_until>now()))
                """).params(tenant,member).query(Boolean.class).single();
    }
    public UUID issue(AdminAuthority actor, GrantEdit edit, UUID campus, OffsetDateTime membershipEnd) {
        Role role=edit.role();
        if (role==null || edit.scopeKind()==null || !role.kinds.contains(edit.scopeKind()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid role or scope type");
        if (actor.member().equals(edit.membershipId()) || role.senior && !actor.institutionWide()) throw AdminAuthority.denied();
        actor.requireDuration(role.senior ? null : campus,edit.validUntil());
        actor.requireScope(campus);
        if (membershipEnd!=null && (edit.validUntil()==null || edit.validUntil().isAfter(membershipEnd))) throw AdminAuthority.denied();
        if (edit.validUntil()!=null && !edit.validUntil().isAfter(OffsetDateTime.now()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Expiry must be in the future");
        boolean duplicate=db.sql("select exists(select from role_grants where tenant_id=? and membership_id=? and role_code=? and "
                +SCOPE_ID+" is not distinct from ?::uuid and revoked_at is null and (valid_until is null or valid_until>now()))")
                .params(actor.tenant(),edit.membershipId(),role.name(),edit.scopeId()).query(Boolean.class).single();
        if (duplicate) throw new ResponseStatusException(HttpStatus.CONFLICT,"A matching grant already exists");
        return db.sql("""
                insert into role_grants(tenant_id,membership_id,role_id,role_code,campus_id,department_id,club_id,laboratory_id,valid_from,valid_until)
                select ?,?,id,code,?,?,?,?,now(),? from roles where code=? returning id
                """).params(actor.tenant(),edit.membershipId(),scope(edit,"CAMPUS"),scope(edit,"DEPARTMENT"),scope(edit,"CLUB"),
                        scope(edit,"LABORATORY"),edit.validUntil(),role.name()).query(UUID.class).single();
    }
    private static UUID scope(GrantEdit edit,String kind) {return kind.equals(edit.scopeKind()) ? edit.scopeId() : null;}

    public Grant get(UUID tenant, UUID id) {
        return db.sql(SELECT+" and id=:id").param("tenant",tenant).param("id",id).query(Grant.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    public void revoke(AdminAuthority actor,Grant grant,UUID campus) {
        if (actor.member().equals(grant.membershipId()) || grant.roleCode().equals("INSTITUTION_ADMIN")) throw AdminAuthority.denied();
        if (Role.valueOf(grant.roleCode()).senior && !actor.institutionWide()) throw AdminAuthority.denied();
        actor.requireScope(campus);
        db.sql("update role_grants set revoked_at=now() where tenant_id=? and id=?").params(actor.tenant(),grant.id()).update();
    }
}
