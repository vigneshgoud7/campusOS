package org.campusos.identity;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InstitutionAccess {
    record Institution(UUID id, String name) {}
    record Account(UUID id, List<Institution> institutions) {
        void requireMembership(UUID tenant) {
            if (institutions.stream().noneMatch(i -> i.id().equals(tenant))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Active membership required");
            }
        }
    }
    record Campus(UUID id, String name) {}
    record Workspace(UUID institutionId, List<Campus> campuses) {}

    private final JdbcClient db;

    InstitutionAccess(JdbcClient db) {
        this.db = db;
    }

    Account account(String issuer, String subject) {
        record Row(UUID user, UUID institution, String name) {}
        var rows = db.sql("select * from own_memberships(?,?)").params(issuer, subject)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3))).list();
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "CampusOS account unavailable");
        return new Account(rows.getFirst().user(), rows.stream().filter(r -> r.institution() != null)
                .map(r -> new Institution(r.institution(), r.name())).toList());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID bind(String issuer, String subject, UUID tenant) {
        var account = account(issuer, subject);
        account.requireMembership(tenant);
        db.sql("select set_config('campusos.tenant_id', ?, true)").param(tenant.toString()).query(String.class).single();
        return db.sql("select id from memberships where tenant_id=? and user_id=? and status='ACTIVE' and (valid_until is null or valid_until>now())")
                .params(tenant,account.id()).query(UUID.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Membership unavailable"));
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Workspace workspace(String issuer, String subject, UUID tenant) {
        bind(issuer, subject, tenant);
        var campuses = db.sql("select id, name from campuses where tenant_id=? order by name,id")
                .param(tenant).query((rs, n) -> new Campus(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return new Workspace(tenant, campuses);
    }
}
