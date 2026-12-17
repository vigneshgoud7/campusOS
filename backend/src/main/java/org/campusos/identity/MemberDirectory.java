package org.campusos.identity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.campusos.authorization.AdminAuthority;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MemberDirectory {
    public record Member(UUID id, String displayName, String status, UUID homeCampusId, OffsetDateTime validUntil) {}
    public record MemberEdit(String subject, String displayName, String status, UUID homeCampusId, OffsetDateTime validUntil) {}
    private static final String SELECT = "select id,display_name,status,home_campus_id,valid_until from memberships where tenant_id=:tenant";
    private final JdbcClient db;
    public MemberDirectory(JdbcClient db) { this.db=db; }

    public List<Member> list(AdminAuthority actor) {
        String filter = actor.institutionWide() ? "" : " and home_campus_id in (:campuses)";
        var query=db.sql(SELECT + filter + " order by display_name,id").param("tenant",actor.tenant());
        if (!actor.institutionWide()) query=query.param("campuses",actor.campuses());
        return query.query(Member.class).list();
    }

    public Member get(AdminAuthority actor, UUID id) {
        var member=db.sql(SELECT+" and id=:id").param("id",id).param("tenant",actor.tenant()).query(Member.class)
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        actor.requireScope(member.homeCampusId());
        return member;
    }

    public UUID save(AdminAuthority actor, String issuer, UUID id, MemberEdit edit) {
        actor.requireScope(null);
        if (actor.member().equals(id)) throw AdminAuthority.denied();
        if (edit.displayName()==null || edit.displayName().isBlank() || edit.displayName().length()>160
                || edit.status()==null || !List.of("ACTIVE","INVITED","DISABLED").contains(edit.status()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid member name or status");
        if (!"DISABLED".equals(edit.status())) actor.requireDuration(null,edit.validUntil());
        if (id==null) {
            if (edit.subject()==null || edit.subject().isBlank() || edit.subject().length()>255)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Supply the Keycloak user subject");
            UUID user=db.sql("select ensure_identity(?,?)").params(issuer,edit.subject().strip()).query(UUID.class).single();
            return db.sql("insert into memberships(tenant_id,user_id,display_name,status,home_campus_id,valid_until) values (?,?,?,?,?,?) returning id")
                    .params(actor.tenant(),user,edit.displayName().strip(),edit.status(),edit.homeCampusId(),edit.validUntil()).query(UUID.class).single();
        }
        Member target=get(actor,id);
        if (!java.util.Objects.equals(edit.homeCampusId(),target.homeCampusId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Home campus is fixed for this membership");
        db.sql("update memberships set display_name=?,status=?,valid_until=? where tenant_id=? and id=?")
                .params(edit.displayName().strip(),edit.status(),edit.validUntil(),actor.tenant(),id).update();
        return id;
    }
}
