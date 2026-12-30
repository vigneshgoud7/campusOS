package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.util.*;
import java.time.OffsetDateTime;
import org.campusos.authorization.AdminAuthority;
import org.campusos.authorization.ScopedRoles;
import org.campusos.audit.AdminAudit;
import org.campusos.identity.MemberDirectory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class CollegeImports {
    record ImportRow(String collegeId,String fullName,String email,String role,String campus,String department,
                     String programme,String branch,String batch,String section) {}
    record ImportRequest(List<ImportRow> rows,boolean confirmHeads) {}
    record RowIssue(int row,String reason) {}
    record ImportResult(List<RowIssue> issues,UUID batchId,int accepted) {}
    record ImportStatus(UUID id,UUID batchId,String collegeId,String fullName,String roleCode,String email,String status,
                        OffsetDateTime createdAt) {}
    record Location(UUID campusId,UUID departmentId,UUID sectionId,String campus,String department,
                    String programme,String branch,String batch,String section) {}
    record Candidate(ImportRow row,Location location) {}

    private final JdbcClient db;
    private final TransactionTemplate transactions;
    private final ScopedRoles roles;
    private final MemberDirectory members;
    private final Academics academics;
    private final AdminAudit audit;

    CollegeImports(JdbcClient db,TransactionTemplate transactions,ScopedRoles roles,MemberDirectory members,
                   Academics academics,AdminAudit audit) {
        this.db=db; this.transactions=transactions; this.roles=roles; this.members=members;
        this.academics=academics; this.audit=audit;
    }

    private static String clean(String s) { return s==null?"":s.strip(); }
    private static String key(String s) { return clean(s).toLowerCase(Locale.ROOT); }

    private Map<List<String>,List<Location>> locations(UUID tenant) {
        var result=new HashMap<List<String>,List<Location>>();
        var rows=db.sql("""
                select c.id campus_id,d.id department_id,s.id section_id,c.name campus,d.name department,
                  p.name programme,b.name branch,y.name batch,s.name section
                from departments d join campuses c on (c.tenant_id,c.id)=(d.tenant_id,d.campus_id)
                left join academic_units s on s.tenant_id=d.tenant_id and s.department_id=d.id and s.kind='SECTION'
                left join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                left join academic_units b on (b.tenant_id,b.id)=(y.tenant_id,y.parent_id)
                left join academic_units p on (p.tenant_id,p.id)=(b.tenant_id,b.parent_id)
                where d.tenant_id=? and not exists(select from academic_departments ad
                    where ad.tenant_id=d.tenant_id and ad.department_id=d.id and not ad.active)
                """).param(tenant).query(Location.class).list();
        var seen=new HashSet<UUID>();
        for(var l:rows) {
            String campus=key(l.campus()),dept=key(l.department());
            if(seen.add(l.departmentId())) result.computeIfAbsent(List.of(campus,dept),k->new ArrayList<>()).add(l);
            if(l.sectionId()!=null) result.computeIfAbsent(List.of(campus,dept,key(l.programme()),key(l.branch()),
                    key(l.batch()),key(l.section())),k->new ArrayList<>()).add(l);
        }
        return result;
    }

    ImportResult process(AdminAuthority a,OidcUser user,ImportRequest request,boolean commit) {
        a.requireDuration(null,null);
        if(request.rows()==null || request.rows().isEmpty() || request.rows().size()>2000)
            throw invalid("Choose a file with 1 to 2,000 people.");
        var ids=new HashSet<String>();
        var emails=new HashSet<String>();
        db.sql("select college_id,email from college_imports where tenant_id=? and cancelled_at is null")
                .param(a.tenant()).query((rs,n)->{ids.add(rs.getString(1));emails.add(rs.getString(2));return true;}).list();
        var locations=locations(a.tenant());
        var issues=new ArrayList<RowIssue>();
        var ready=new ArrayList<Candidate>();
        int number=1;
        for(var raw:request.rows()) {
            number++;
            if(raw==null) throw invalid("Empty row.");
            String id=clean(raw.collegeId()).toUpperCase(Locale.ROOT),email=key(raw.email()),name=clean(raw.fullName());
            String role=clean(raw.role()).toUpperCase(Locale.ROOT);
            var errors=new ArrayList<String>();
            if(!id.matches("[A-Z0-9][A-Z0-9._/-]{0,49}")) errors.add("Invalid roll or employee ID");
            else if(!ids.add(id)) errors.add("Duplicate college ID");
            if(email.length()>254 || !email.matches("[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+\\.[^@\\s\\p{Cntrl}]+"))
                errors.add("Invalid college email");
            else if(!emails.add(email)) errors.add("Duplicate college email");
            if(email.equals(key(user.getEmail()))) errors.add("Cannot import yourself");
            if(name.isEmpty()||name.length()>160||name.codePoints().anyMatch(Character::isISOControl)) errors.add("Invalid full name");
            if(!Set.of("STUDENT","FACULTY","HOD").contains(role)) errors.add("Choose STUDENT, FACULTY or HOD");
            var path=new ArrayList<>(List.of(key(raw.campus()),key(raw.department())));
            var course=List.of(key(raw.programme()),key(raw.branch()),key(raw.batch()),key(raw.section()));
            if(role.equals("STUDENT")) path.addAll(course);
            else if(course.stream().anyMatch(s->!s.isEmpty())) errors.add("Leave programme through section blank for staff");
            var found=locations.getOrDefault(path,List.of());
            if(found.size()!=1) errors.add("Check campus, active department and student section path");
            if(!errors.isEmpty()) issues.add(new RowIssue(number,String.join(". ",errors)));
            else ready.add(new Candidate(new ImportRow(id,name,email,role,null,null,null,null,null,null),found.getFirst()));
        }
        if(!commit || !issues.isEmpty()) return new ImportResult(issues,null,ready.size());
        long heads=ready.stream().filter(c->c.row.role.equals("HOD")).count();
        if(heads>0&&!request.confirmHeads()) throw invalid("Confirm HOD access before continuing.");
        UUID batch=UUID.randomUUID();
        for(var c:ready) {
            var r=c.row; var l=c.location;
            db.sql("""
                    insert into college_imports(tenant_id,batch_id,invited_by,issuer,college_id,full_name,email,
                       role_code,campus_id,department_id,section_id) values (?,?,?,?,?,?,?,?,?,?,?)
                    """).params(a.tenant(),batch,a.member(),user.getIssuer().toString(),r.collegeId,r.fullName,r.email,
                    r.role,l.campusId,l.departmentId,r.role.equals("STUDENT")?l.sectionId:null).update();
        }
        audit.record(a.tenant(),a.member(),"IMPORT_CONFIRMED","COLLEGE_IMPORT",batch,Map.of("count",ready.size(),"heads",heads));
        return new ImportResult(List.of(),batch,ready.size());
    }

    List<ImportStatus> history(AdminAuthority a) {
        a.requireScope(null);
        return db.sql("""
                select id,batch_id,college_id,full_name,role_code,email,created_at,
                  case when cancelled_at is not null then 'Cancelled' when member_id is not null then 'Active'
                    when expires_at<=now() then 'Expired' else 'Pending' end status
                from college_imports where tenant_id=? order by created_at desc,college_id
                """).param(a.tenant()).query(ImportStatus.class).list();
    }

    UUID cancel(AdminAuthority a,UUID id) {
        a.requireScope(null);
        if(db.sql("""
                update college_imports set cancelled_at=now() where tenant_id=? and id=? and cancelled_at is null
                and member_id is null
                """).params(a.tenant(),id).update()!=1) throw conflict("This invitation is no longer pending.");
        audit.record(a.tenant(),a.member(),"IMPORT_CANCELLED","COLLEGE_IMPORT",id,Map.of());
        return id;
    }

    // Only an authenticated OIDC login can claim a pending row. Never use an editable profile email.
    @EventListener
    public void signedIn(InteractiveAuthenticationSuccessEvent event) {
        if(!(event.getAuthentication().getPrincipal() instanceof OidcUser user)
                || !Boolean.TRUE.equals(user.getEmailVerified()) || key(user.getEmail()).isEmpty()) return;
        String issuer=user.getIssuer().toString(),email=key(user.getEmail());
        var colleges=transactions.execute(tx->{
            db.sql("select set_config('campusos.verified_email',?,true)").param(email).query(String.class).single();
            db.sql("select set_config('campusos.login_issuer',?,true)").param(issuer).query(String.class).single();
            return db.sql("""
                    select tenant_id from college_imports where issuer=? and email=? and cancelled_at is null
                      and member_id is null and expires_at>now()
                    """).params(issuer,email).query(UUID.class).list();
        });
        for(UUID tenant:colleges) {
            try {
                transactions.executeWithoutResult(tx->activate(tenant,issuer,email,user.getSubject()));
            } catch(ResponseStatusException ex) {
                // Revoked administrators cannot issue new access. Keep unrelated memberships usable.
                if(ex.getStatusCode().value()!=403) throw ex;
            }
        }
    }

    private void activate(UUID tenant,String issuer,String email,String subject) {
        db.sql("select set_config('campusos.tenant_id',?,true)").param(tenant.toString()).query(String.class).single();
        db.sql("select pg_advisory_xact_lock(hashtextextended(?,5))").param(tenant.toString()).query((rs,n)->true).single();
        record Invite(UUID id,UUID invitedBy,String fullName,String roleCode,UUID campusId,UUID departmentId,UUID sectionId) {}
        var invite=db.sql("""
                select i.id,i.invited_by,i.full_name,i.role_code,i.campus_id,i.department_id,i.section_id
                from college_imports i join memberships m on (m.tenant_id,m.id)=(i.tenant_id,i.invited_by)
                where i.tenant_id=? and i.issuer=? and i.email=? and i.cancelled_at is null and i.member_id is null
                  and i.expires_at>now() and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                  and not exists(select from academic_departments d where d.tenant_id=i.tenant_id
                    and d.department_id=i.department_id and not d.active)
                for update of i
                """).params(tenant,issuer,email).query(Invite.class).optional().orElse(null);
        if(invite==null) return;
        var admin=roles.authority(tenant,invite.invitedBy);
        admin.requireDuration(null,null);
        UUID user=db.sql("select ensure_identity(?,?)").params(issuer,subject).query(UUID.class).single();
        if(db.sql("select exists(select from memberships where tenant_id=? and user_id=?)")
                .params(tenant,user).query(Boolean.class).single()) return;
        UUID member=members.save(admin,issuer,null,new MemberDirectory.MemberEdit(subject,invite.fullName,"ACTIVE",invite.campusId,null));
        roles.issue(admin,new ScopedRoles.GrantEdit(member,ScopedRoles.Role.valueOf(invite.roleCode),"DEPARTMENT",
                invite.departmentId,null),invite.campusId,null);
        if(invite.sectionId!=null) academics.enrol(admin,invite.departmentId,new Academics.Enrolment(member,invite.sectionId));
        db.sql("update college_imports set member_id=?,activated_at=now() where tenant_id=? and id=?")
                .params(member,tenant,invite.id).update();
        audit.record(tenant,admin.member(),"IMPORT_ACTIVATED","MEMBERSHIP",member,Map.of("invitation",invite.id,"role",invite.roleCode));
    }
}
