package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.campusos.authorization.AdminAuthority;
import org.campusos.organization.OrganizationDirectory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class Academics {
    private final JdbcClient db;
    private final OrganizationDirectory directory;

    Academics(JdbcClient db, OrganizationDirectory directory) {
        this.db = db;
        this.directory = directory;
    }

    record DepartmentSettings(String code, UUID hodId, boolean active) {}
    enum Level { PROGRAMME, BRANCH, BATCH, SECTION }
    record AcademicUnit(UUID id, Level kind, UUID parentId, String name, String academicYear, Integer semester, UUID advisorId) {}
    record Enrolment(UUID studentId, UUID sectionId) {}
    record AcademicRoute(UUID resourceId, long revision, UUID defaultId, UUID facultyId, UUID hodId, UUID adminId) {}
    record Venue(UUID id, String name, UUID departmentId, long revision, UUID defaultId, UUID facultyId, UUID hodId, UUID adminId) {}
    record PublicationOption(UUID id, String name) {}
    record AcademicPlan(DepartmentSettings settings, List<AcademicUnit> units, List<Enrolment> enrolments,
                        List<Venue> venues, List<PublicationOption> workflows) {}

    private UUID campus(AdminAuthority actor, UUID dept) {
        return directory.get(actor, OrganizationDirectory.Kind.DEPARTMENT, dept).campusId();
    }

    private static final String WORKFLOWS = """
            select d.id,d.name from workflow_definitions d
            join lateral (select graph from workflow_versions v where v.tenant_id=d.tenant_id
                and v.definition_id=d.id order by number desc limit 1) v on true
            where d.tenant_id=? and (d.department_id is null or d.department_id=?)
            and jsonb_exists(v.graph,'stages') order by d.name
            """;

    AcademicPlan read(AdminAuthority a, UUID dept) {
        UUID campus = campus(a, dept);
        var settings = db.sql("select code,hod_id,active from academic_departments where tenant_id=? and department_id=?")
                .params(a.tenant(),dept).query(DepartmentSettings.class).optional().orElse(new DepartmentSettings(null,null,true));
        var units = db.sql("""
                select id,kind,parent_id,name,academic_year,semester,advisor_id from academic_units
                where tenant_id=? and department_id=? order by name
                """).params(a.tenant(),dept).query(AcademicUnit.class).list();
        var students = db.sql("""
                select student_id,section_id from academic_enrolments
                where tenant_id=? and department_id=? and section_id is not null
                """).params(a.tenant(),dept).query(Enrolment.class).list();
        List<Venue> venues = a.institutionWide() ? db.sql("""
                select r.id,r.name,r.department_id,p.revision,
                    (p.rules->>'workspaceWorkflowId')::uuid default_id,(p.rules->>'facultyWorkflowId')::uuid faculty_id,
                    (p.rules->>'hodWorkflowId')::uuid hod_id,(p.rules->>'adminWorkflowId')::uuid admin_id
                from resources r join lateral (select * from resource_policies p
                    where p.tenant_id=r.tenant_id and p.resource_id=r.id order by revision desc limit 1) p on true
                where r.tenant_id=? and r.campus_id=? and (r.department_id=? or (r.department_id is null and p.rules='{}'))
                    and not jsonb_exists(p.rules,'workflowId') and p.effective_at<=now() order by r.name
                """).params(a.tenant(),campus,dept).query(Venue.class).list() : List.of();
        return new AcademicPlan(settings, units, students, venues, a.institutionWide()
                ? db.sql(WORKFLOWS).params(a.tenant(),dept).query(PublicationOption.class).list() : List.of());
    }

    private void checkMember(AdminAuthority a, UUID dept, UUID id, String role) {
        if (id == null || !db.sql("""
                select exists(select from memberships m join role_grants g on g.tenant_id=m.tenant_id and g.membership_id=m.id
                    where m.tenant_id=? and m.id=? and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                    and g.department_id=? and g.role_code=? and g.revoked_at is null and g.valid_from<=now()
                    and (g.valid_until is null or g.valid_until>now()) and (? or m.home_campus_id=?))
                """).params(a.tenant(),id,dept,role,a.institutionWide(),campus(a,dept)).query(Boolean.class).single()) {
            throw invalid("Choose an active member with a current " + role + " grant in this department.");
        }
    }

    UUID configure(AdminAuthority a, UUID dept, DepartmentSettings edit) {
        campus(a,dept);
        a.requireScope(null);
        String code = required(edit.code(),24,"Department code").toUpperCase(Locale.ROOT);
        if (edit.hodId()!=null) checkMember(a,dept,edit.hodId(),"HOD");
        db.sql("""
                insert into academic_departments(tenant_id,department_id,code,hod_id,active) values (?,?,?,?,?)
                on conflict (tenant_id,department_id) do update set code=excluded.code,hod_id=excluded.hod_id,active=excluded.active
                """).params(a.tenant(),dept,code,edit.hodId(),edit.active()).update();
        return dept;
    }

    UUID save(AdminAuthority a, UUID dept, AcademicUnit edit) {
        campus(a,dept);
        String name = required(edit.name(),100,"Name");
        if (edit.kind()==null || (edit.kind()==Level.PROGRAMME)!=(edit.parentId()==null))
            throw invalid("Choose the correct parent for this academic level.");
        boolean batch = edit.kind()==Level.BATCH;
        String year = batch ? required(edit.academicYear(),30,"Academic year") : null;
        if (batch && (edit.semester()==null || edit.semester()<1 || edit.semester()>40))
            throw invalid("Choose a semester from 1 to 40.");
        if (edit.advisorId()!=null) {
            if (edit.kind()!=Level.SECTION) throw invalid("Only sections can have advisors.");
            checkMember(a,dept,edit.advisorId(),"FACULTY");
        }
        if (edit.id()==null) return db.sql("""
                insert into academic_units(tenant_id,department_id,kind,parent_id,name,academic_year,semester,advisor_id)
                values (?,?,?,?,?,?,?,?) returning id
                """).params(a.tenant(),dept,edit.kind().name(),edit.parentId(),name,year,edit.semester(),edit.advisorId())
                .query(UUID.class).single();
        return db.sql("""
                update academic_units set name=?,academic_year=?,semester=?,advisor_id=?
                where tenant_id=? and department_id=? and id=? and kind=? and parent_id is not distinct from ?::uuid returning id
                """).params(name,year,edit.semester(),edit.advisorId(),a.tenant(),dept,edit.id(),edit.kind().name(),edit.parentId())
                .query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
    }

    UUID enrol(AdminAuthority a, UUID dept, Enrolment edit) {
        campus(a,dept);
        checkMember(a,dept,edit.studentId(),"STUDENT");
        db.sql("""
                insert into academic_enrolments(tenant_id,department_id,student_id,section_id) values (?,?,?,?)
                on conflict (tenant_id,department_id,student_id) do update set section_id=excluded.section_id
                """).params(a.tenant(),dept,edit.studentId(),edit.sectionId()).update();
        return edit.studentId();
    }

    UUID route(AdminAuthority a, UUID dept, AcademicRoute edit) {
        a.requireScope(null);
        UUID campus = campus(a,dept);
        var allowed = db.sql(WORKFLOWS).params(a.tenant(),dept).query(PublicationOption.class).list()
                .stream().map(PublicationOption::id).toList();
        if (edit.defaultId()==null || java.util.stream.Stream.of(edit.defaultId(),edit.facultyId(),edit.hodId(),edit.adminId())
                .anyMatch(id -> id!=null && !allowed.contains(id))) throw invalid("Choose published workflows for this department.");
        var locked = db.sql("""
                select id from resources where tenant_id=? and id=? and campus_id=?
                and (department_id=? or department_id is null) for update
                """).params(a.tenant(),edit.resourceId(),campus,dept).query(UUID.class).optional().orElseThrow(WorkspaceAccess::notFound);
        int created = db.sql("""
                insert into resource_policies(tenant_id,resource_id,revision,rules,effective_at)
                select p.tenant_id,p.resource_id,p.revision+1,
                    (p.rules - 'bookingOnly' - 'workspaceWorkflowId' - 'facultyWorkflowId' - 'hodWorkflowId' - 'adminWorkflowId')
                    || jsonb_strip_nulls(jsonb_build_object('workspaceWorkflowId',?::uuid,'facultyWorkflowId',?::uuid,
                        'hodWorkflowId',?::uuid,'adminWorkflowId',?::uuid)),clock_timestamp()
                from resource_policies p join resources r on r.tenant_id=p.tenant_id and r.id=p.resource_id
                where p.tenant_id=? and p.resource_id=? and p.revision=? and p.effective_at<=now()
                and (r.department_id is not null or p.rules='{}') and not jsonb_exists(p.rules,'workflowId')
                and not exists(select from resource_policies n where n.tenant_id=p.tenant_id and n.resource_id=p.resource_id
                    and n.revision>p.revision)
                """).params(edit.defaultId(),edit.facultyId(),edit.hodId(),edit.adminId(),a.tenant(),locked,edit.revision()).update();
        if (created!=1) throw conflict("Booking policy changed or is managed elsewhere. Refresh before editing.");
        db.sql("update resources set department_id=?,version=version+1 where tenant_id=? and id=?")
                .params(dept,a.tenant(),locked).update();
        return locked;
    }
}
