package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class SubjectDesk {
    private final JdbcClient db;
    private final Timetable timetable;
    private final WorkspaceActivity activity;

    SubjectDesk(JdbcClient db, Timetable timetable, WorkspaceActivity activity) {
        this.db=db;
        this.timetable=timetable;
        this.activity=activity;
    }

    record Subject(UUID id, UUID departmentId, String department, String section, String academicYear,
                   int semester, String code, String title, UUID facultyId, String faculty, int revision,
                   boolean editable, boolean teaching, String office, String officeHours) {}
    record SubjectDirectory(List<Timetable.TeachingDepartment> departments, List<Subject> subjects) {}
    record SubjectAllocation(UUID departmentId, UUID sectionId, UUID facultyId, String code, String title) {}
    record SubjectChange(int revision, UUID facultyId, boolean archive) {}

    SubjectDirectory directory(WorkspaceAccess a) {
        var heads=db.sql(Timetable.DEPARTMENTS+" order by c.name,d.name").param(a.tenant())
                .query(Timetable.TeachingDepartment.class).list().stream()
                .filter(d->a.can("HOD",d.campusId(),d.id(),null)).toList();
        var subjects=db.sql("""
                select o.*,d.name department,d.campus_id,m.display_name faculty,f.office,f.office_hours,
                """+Timetable.SECTION+"""
                as section,exists(select from academic_enrolments e where e.tenant_id=o.tenant_id
                  and e.section_id=o.section_id and e.student_id=?) enrolled
                from subject_offerings o
                join departments d on (d.tenant_id,d.id)=(o.tenant_id,o.department_id)
                join memberships m on (m.tenant_id,m.id)=(o.tenant_id,o.faculty_id)
                left join faculty_availability f on (f.tenant_id,f.member_id)=(o.tenant_id,o.faculty_id)
                    and f.share_with_classes and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                    and exists(select from role_grants g where g.tenant_id=o.tenant_id and g.membership_id=m.id
                        and g.department_id=o.department_id and g.role_code='FACULTY' and g.revoked_at is null
                        and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now()))
                join academic_units s on (s.tenant_id,s.id)=(o.tenant_id,o.section_id)
                """+Timetable.PARENTS+"""
                where o.tenant_id=? and o.archived_at is null
                  and o.semester=y.semester and o.academic_year=y.academic_year
                order by d.name,o.code,section
                """).params(a.member(),a.tenant()).query((rs,n)->{
                    UUID dept=rs.getObject("department_id",UUID.class), campus=rs.getObject("campus_id",UUID.class);
                    UUID faculty=rs.getObject("faculty_id",UUID.class);
                    boolean head=a.can("HOD",campus,dept,null);
                    boolean teaching=faculty.equals(a.member()) && a.can("FACULTY",campus,dept,null);
                    boolean enrolled=rs.getBoolean("enrolled") && a.can("STUDENT",campus,dept,null);
                    if (!head && !teaching && !enrolled) return null;
                    return new Subject(rs.getObject("id",UUID.class),dept,rs.getString("department"),rs.getString("section"),
                            rs.getString("academic_year"),rs.getInt("semester"),rs.getString("code"),rs.getString("title"),
                            faculty,rs.getString("faculty"),rs.getInt("revision"),head,teaching,
                            enrolled?rs.getString("office"):null,enrolled?rs.getString("office_hours"):null);
                }).list().stream().filter(java.util.Objects::nonNull).toList();
        return new SubjectDirectory(heads,subjects);
    }

    List<String> roster(WorkspaceAccess a,UUID id) {
        record Owner(UUID campusId, UUID departmentId, UUID facultyId) {}
        var owner=db.sql("""
                select d.campus_id,o.department_id,o.faculty_id from subject_offerings o
                join departments d on (d.tenant_id,d.id)=(o.tenant_id,o.department_id)
                where o.tenant_id=? and o.id=? and o.archived_at is null for share of o
                """).params(a.tenant(),id).query(Owner.class).optional().orElseThrow(WorkspaceAccess::forbidden);
        if (!a.can("HOD",owner.campusId(),owner.departmentId(),null)
                && !(owner.facultyId().equals(a.member()) && a.can("FACULTY",owner.campusId(),owner.departmentId(),null)))
            throw forbidden();
        return db.sql("""
                select m.display_name from subject_offerings o
                join departments d on (d.tenant_id,d.id)=(o.tenant_id,o.department_id)
                join academic_units s on (s.tenant_id,s.id)=(o.tenant_id,o.section_id)
                join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                join academic_enrolments e on (e.tenant_id,e.section_id)=(o.tenant_id,o.section_id)
                join memberships m on (m.tenant_id,m.id)=(e.tenant_id,e.student_id)
                where o.tenant_id=? and o.id=? and o.archived_at is null
                  and o.semester=y.semester and o.academic_year=y.academic_year
                  and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                  and exists(select from role_grants g where g.tenant_id=m.tenant_id and g.membership_id=m.id
                    and g.role_code='STUDENT' and (g.department_id is null or g.department_id=o.department_id)
                    and (g.campus_id is null or g.campus_id=d.campus_id)
                    and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now()))
                order by m.display_name,m.id
                """).params(a.tenant(),id).query(String.class).list();
    }

    private Timetable.TeachingDepartment head(WorkspaceAccess a,UUID dept) {
        var d=timetable.department(a,dept);
        if (!a.can("HOD",d.campusId(),dept,null)) throw forbidden();
        return d;
    }

    private void validateFaculty(WorkspaceAccess a,UUID dept,UUID faculty) {
        if (db.sql("select exists(select from academic_departments where tenant_id=? and department_id=? and not active)")
                .params(a.tenant(),dept).query(Boolean.class).single()) throw conflict("This department is closed.");
        if (timetable.options(a,dept).faculty().stream().noneMatch(f->f.id().equals(faculty)))
            throw invalid("Choose an active faculty member in this department.");
    }

    UUID allocate(WorkspaceAccess a,SubjectAllocation edit) {
        var d=head(a,edit.departmentId());
        validateFaculty(a,d.id(),edit.facultyId());
        String code=required(edit.code(),24,"Subject code").toUpperCase(Locale.ROOT);
        String title=required(edit.title(),120,"Subject name");
        var id=db.sql("""
                insert into subject_offerings(tenant_id,department_id,section_id,academic_year,semester,code,title,faculty_id)
                select s.tenant_id,s.department_id,s.id,y.academic_year,y.semester,?,?,?
                from academic_units s join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                where s.tenant_id=? and s.department_id=? and s.id=? and s.kind='SECTION'
                on conflict do nothing returning id
                """).params(code,title,edit.facultyId(),a.tenant(),d.id(),edit.sectionId()).query(UUID.class).optional()
                .orElseThrow(()->conflict("Check the section and whether this code is already allocated for this semester."));
        activity.audit(a,"SUBJECT_ALLOCATED","SUBJECT",id,d.campusId(),code+" · "+title);
        activity.notify(a,edit.facultyId(),"New subject · "+code+" · "+title);
        return id;
    }

    UUID change(WorkspaceAccess a,UUID id,SubjectChange edit) {
        var old=directory(a).subjects().stream().filter(s->s.id().equals(id) && s.editable())
                .findFirst().orElseThrow(WorkspaceAccess::forbidden);
        var d=head(a,old.departmentId());
        UUID next=edit.archive()?old.facultyId():edit.facultyId();
        if (!edit.archive()) validateFaculty(a,d.id(),next);
        if (db.sql("""
                update subject_offerings set faculty_id=?,revision=revision+1,
                    archived_at=case when ? then now() else null end
                where tenant_id=? and id=? and revision=? and archived_at is null
                """).params(next,edit.archive(),a.tenant(),id,edit.revision()).update()!=1)
            throw conflict("The allocation changed. Refresh Subjects and try again.");
        String action=edit.archive()?"Subject archived":"Faculty changed";
        activity.audit(a,edit.archive()?"SUBJECT_ARCHIVED":"SUBJECT_REASSIGNED","SUBJECT",id,d.campusId(),
                old.code()+" · "+old.facultyId()+" → "+next);
        activity.notify(a,old.facultyId(),action+" · "+old.code());
        if (!next.equals(old.facultyId())) activity.notify(a,next,"New subject · "+old.code()+" · "+old.title());
        return id;
    }
}
