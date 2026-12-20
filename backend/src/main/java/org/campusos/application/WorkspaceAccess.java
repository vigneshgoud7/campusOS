package org.campusos.application;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;

record WorkspaceAccess(UUID tenant, UUID member, List<Grant> grants) {
    record Grant(String roleCode, UUID campusId, UUID departmentId, UUID clubId, UUID laboratoryId) {
        boolean matches(UUID campus, UUID department, UUID laboratory) {
            return (campusId == null || campusId.equals(campus))
                    && (departmentId == null || departmentId.equals(department))
                    && (laboratoryId == null || laboratoryId.equals(laboratory)) && clubId == null;
        }
    }

    static WorkspaceAccess resolve(JdbcClient db, UUID tenant, UUID member, boolean privilegedSession) {
        var grants = db.sql("""
                select role_code,campus_id,department_id,club_id,laboratory_id from role_grants
                where tenant_id=? and membership_id=? and revoked_at is null and valid_from<=now()
                      and (valid_until is null or valid_until>now())
                """).params(tenant, member).query(Grant.class).list();
        if (!privilegedSession) {
            grants = grants.stream().filter(grant -> !List.of("CAMPUS_ADMIN", "INSTITUTION_ADMIN").contains(grant.roleCode())).toList();
        }
        return new WorkspaceAccess(tenant, member, grants);
    }

    boolean has(String... roles) {
        return grants.stream().anyMatch(g -> List.of(roles).contains(g.roleCode()));
    }

    boolean institutionAdmin() {
        return grants.stream().anyMatch(g -> g.roleCode().equals("INSTITUTION_ADMIN") && g.matches(null, null, null));
    }

    boolean can(String role, UUID campus, UUID department, UUID laboratory) {
        return grants.stream().anyMatch(g -> g.roleCode().equals(role) && g.matches(campus, department, laboratory));
    }

    boolean managesResource(UUID campus, UUID department, UUID laboratory) {
        return institutionAdmin() || can("CAMPUS_ADMIN", campus, null, null)
                || can("RESOURCE_MANAGER", campus, department, laboratory);
    }

    boolean dispatches(UUID campus) {
        return institutionAdmin() || can("CAMPUS_ADMIN", campus, null, null)
                || can("FACILITIES_DISPATCHER", campus, null, null);
    }

    boolean fullAudit() {
        return institutionAdmin() || can("AUDITOR", null, null, null);
    }

    List<UUID> auditCampuses() {
        return grants.stream().filter(g -> g.campusId() != null && g.departmentId() == null
                && g.clubId() == null && g.laboratoryId() == null
                && List.of("CAMPUS_ADMIN", "AUDITOR").contains(g.roleCode()))
                .map(Grant::campusId).distinct().toList();
    }

    static ResponseStatusException invalid(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "This action is outside your current role or scope.");
    }

    static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "This record is unavailable in your workspace.");
    }

    static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }

    static String required(String value, int limit, String label) {
        if (value == null || value.isBlank() || value.strip().length() > limit) {
            throw invalid(label + " must contain 1 to " + limit + " characters.");
        }
        return value.strip();
    }
}
