package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class Attendance {
    private final JdbcClient db;
    private final WorkspaceActivity activity;
    Attendance(JdbcClient db,WorkspaceActivity activity) { this.db=db; this.activity=activity; }

    record Pupil(UUID id,String name,String collegeId,Boolean present) {}
    record Register(int revision,boolean submitted,boolean locked,List<Pupil> pupils) {}
    record Mark(UUID id,Boolean present) {}
    record AttendanceEdit(int revision,boolean submit,List<Mark> marks) {}
    record AttendanceTotal(UUID id,String code,String title,String academicYear,int semester,int attended,int conducted) {}
    private record Session(UUID campusId,UUID departmentId,UUID sectionId,UUID facultyId,OffsetDateTime starts,
                           int revision,boolean submitted,boolean locked) {}

    private Session session(WorkspaceAccess a,UUID id) {
        var s=db.sql("""
                select d.campus_id,t.department_id,t.section_id,t.faculty_id,lower(h.slot) starts,
                    coalesce(r.revision,0) revision,r.submitted_at is not null submitted,
                    coalesce(r.submitted_at+interval '24 hours'<=now(),false) locked
                from teaching_sessions t
                join departments d on (d.tenant_id,d.id)=(t.tenant_id,t.department_id)
                join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                join subject_offerings o on (o.tenant_id,o.id,o.faculty_id)=(t.tenant_id,t.offering_id,t.faculty_id)
                join academic_units s on (s.tenant_id,s.id)=(o.tenant_id,o.section_id)
                join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                left join attendance_sheets r on (r.tenant_id,r.session_id)=(t.tenant_id,t.id)
                where t.tenant_id=? and t.id=? and t.kind<>'EXAM' and h.restored_at is null
                    and o.archived_at is null and o.semester=y.semester and o.academic_year=y.academic_year
                    and lower(h.slot)<=now()
                for share of o
                """).params(a.tenant(),id).query(Session.class).optional().orElseThrow(WorkspaceAccess::notFound);
        if(!a.member().equals(s.facultyId) || !a.can("FACULTY",s.campusId,s.departmentId,null)) throw forbidden();
        return s;
    }

    Register read(WorkspaceAccess a,UUID id) {
        var s=session(a,id);
        var pupils=db.sql("""
                select m.id,m.display_name as name,coalesce(i.college_id,'') college_id,k.present
                from memberships m
                left join college_imports i on (i.tenant_id,i.member_id)=(m.tenant_id,m.id)
                left join attendance_marks k on (k.tenant_id,k.student_id)=(m.tenant_id,m.id) and k.session_id=:session
                where m.tenant_id=:tenant and (k.session_id is not null or (:rev=0 and
                  exists(select from section_history e where e.tenant_id=m.tenant_id and e.student_id=m.id
                    and e.section_id=:section and e.started_at<=:time and (e.ended_at is null or e.ended_at>:time))
                  and exists(select from role_grants g where g.tenant_id=m.tenant_id and g.membership_id=m.id
                    and g.role_code='STUDENT' and (g.department_id is null or g.department_id=:dept)
                    and (g.campus_id is null or g.campus_id=:campus) and g.valid_from<=:time
                    and (g.valid_until is null or g.valid_until>:time) and (g.revoked_at is null or g.revoked_at>:time))
                  and (m.valid_until is null or m.valid_until>:time)))
                order by i.college_id,m.display_name,m.id
                """).param("tenant",a.tenant()).param("session",id).param("rev",s.revision)
                .param("section",s.sectionId).param("time",s.starts).param("dept",s.departmentId)
                .param("campus",s.campusId).query(Pupil.class).list();
        return new Register(s.revision,s.submitted,s.locked,pupils);
    }

    Register save(WorkspaceAccess a,UUID id,AttendanceEdit edit) {
        db.sql("select pg_advisory_xact_lock(hashtextextended(?,18))").param(id.toString()).query((rs,n)->true).single();
        var old=read(a,id);
        if(edit.revision!=old.revision || old.locked || old.submitted&&!edit.submit)
            throw conflict("This register changed or is locked. Reopen it to review the latest marks.");
        if(edit.marks==null || old.pupils.isEmpty() || edit.marks.size()!=old.pupils.size())
            throw invalid("Check the class list before saving.");
        var ids=new HashSet<UUID>();
        old.pupils.forEach(p->ids.add(p.id));
        for(var m:edit.marks)
            if(m==null||!ids.remove(m.id)||edit.submit&&m.present==null)
                throw invalid("Mark each enrolled student once before submitting.");
        db.sql("""
                insert into attendance_sheets(tenant_id,session_id,revision,submitted_at)
                values (?,?,1,case when ? then now() end)
                on conflict(tenant_id,session_id) do update set revision=attendance_sheets.revision+1,
                    submitted_at=coalesce(attendance_sheets.submitted_at,excluded.submitted_at)
                """).params(a.tenant(),id,edit.submit).update();
        for(var m:edit.marks) db.sql("""
                insert into attendance_marks(tenant_id,session_id,student_id,present) values (?,?,?,?)
                on conflict(tenant_id,session_id,student_id) do update set present=excluded.present
                """).params(a.tenant(),id,m.id,m.present).update();
        activity.audit(a,old.submitted?"ATTENDANCE_CORRECTED":edit.submit?"ATTENDANCE_SUBMITTED":"ATTENDANCE_DRAFT",
                "TEACHING_SESSION",id,session(a,id).campusId,"Attendance revision "+(old.revision+1));
        return read(a,id);
    }

    List<AttendanceTotal> totals(WorkspaceAccess a) {
        if(!a.has("STUDENT")) throw forbidden();
        return db.sql("""
                select o.id,o.code,o.title,o.academic_year,o.semester,o.department_id,d.campus_id,
                    count(*) filter(where k.present) attended,count(*) conducted
                from attendance_marks k join attendance_sheets r using(tenant_id,session_id)
                join teaching_sessions t on (t.tenant_id,t.id)=(k.tenant_id,k.session_id)
                join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                join subject_offerings o on (o.tenant_id,o.id)=(t.tenant_id,t.offering_id)
                join departments d on (d.tenant_id,d.id)=(o.tenant_id,o.department_id)
                where k.tenant_id=? and k.student_id=? and r.submitted_at is not null and h.restored_at is null
                  and exists(select from academic_enrolments e
                     join academic_units s on (s.tenant_id,s.id)=(e.tenant_id,e.section_id)
                     join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                     where e.tenant_id=o.tenant_id and e.student_id=k.student_id and e.department_id=o.department_id
                       and y.academic_year=o.academic_year and y.semester=o.semester)
                group by o.id,d.campus_id order by o.code,o.id
                """).params(a.tenant(),a.member()).query((rs,n)->{
                    if(!a.can("STUDENT",rs.getObject("campus_id",UUID.class),rs.getObject("department_id",UUID.class),null))return null;
                    return new AttendanceTotal(rs.getObject("id",UUID.class),rs.getString("code"),rs.getString("title"),
                        rs.getString("academic_year"),rs.getInt("semester"),rs.getInt("attended"),rs.getInt("conducted"));
                }).list().stream().filter(Objects::nonNull).toList();
    }
}
