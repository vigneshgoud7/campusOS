package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class Timetable {
    private final JdbcClient db;
    private final WorkspaceActivity activity;

    Timetable(JdbcClient db, WorkspaceActivity activity) {
        this.db=db;
        this.activity=activity;
    }

    record TeachingDepartment(UUID id, UUID campusId, String name, String campus, String zone) {}
    record TeachingOption(UUID id, String name) {}
    record TeachingSubject(UUID id,UUID sectionId,UUID facultyId,String title) {}
    record TeachingOptions(List<TeachingOption> sections,List<TeachingOption> faculty,List<TeachingOption> rooms,
                           List<TeachingSubject> subjects) {}
    record SessionEdit(UUID departmentId, UUID sectionId, UUID facultyId, UUID resourceId, String course,
                       String kind, LocalDate firstDate, LocalTime startTime, LocalTime endTime, int weeks,
                       Set<LocalDate> skipDates, UUID offeringId) {}
    record Lesson(UUID id, UUID departmentId, String department, String campus, String zone, UUID sectionId,
                  String section, UUID facultyId, String faculty, String room, String course, String kind,
                  OffsetDateTime startAt, OffsetDateTime endAt, boolean disrupted, boolean editable, String attendance) {}
    record Week(List<TeachingDepartment> departments, List<Lesson> lessons) {}

    private boolean manages(WorkspaceAccess a, UUID campus, UUID dept) {
        return a.institutionAdmin() || a.can("CAMPUS_ADMIN",campus,null,null) || a.can("HOD",campus,dept,null);
    }

    static final String DEPARTMENTS = """
            select d.id,d.campus_id,d.name,c.name campus,c.iana_zone zone
            from departments d join campuses c on (c.tenant_id,c.id)=(d.tenant_id,d.campus_id)
            where d.tenant_id=?
            """;

    TeachingDepartment department(WorkspaceAccess a, UUID id) {
        var d=db.sql(DEPARTMENTS+" and d.id=?").params(a.tenant(),id).query(TeachingDepartment.class)
                .optional().orElseThrow(WorkspaceAccess::notFound);
        if (!manages(a,d.campusId(),id)) throw forbidden();
        return d;
    }

    static final String SECTION = """
            concat(p.name,' / ',b.name,' / ',y.name,' / ',s.name)
            """;
    static final String PARENTS = """
            join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
            join academic_units b on (b.tenant_id,b.id)=(y.tenant_id,y.parent_id)
            join academic_units p on (p.tenant_id,p.id)=(b.tenant_id,b.parent_id)
            """;

    TeachingOptions options(WorkspaceAccess a, UUID dept) {
        department(a,dept);
        var sections=db.sql("select s.id,"+SECTION+" as name from academic_units s "+PARENTS+
                " where s.tenant_id=? and s.department_id=? and s.kind='SECTION' order by name")
                .params(a.tenant(),dept).query(TeachingOption.class).list();
        var faculty=db.sql("""
                select distinct m.id,m.display_name as name from memberships m
                join role_grants g on (g.tenant_id,g.membership_id)=(m.tenant_id,m.id)
                where m.tenant_id=? and g.department_id=? and g.role_code='FACULTY'
                and m.status='ACTIVE' and (m.valid_until is null or m.valid_until>now())
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                order by name
                """).params(a.tenant(),dept).query(TeachingOption.class).list();
        var rooms=db.sql("""
                select id,concat(name,' · ',capacity,' seats') as name from resources
                where tenant_id=? and department_id=? and status='ACTIVE' and type in ('ROOM','LAB','HALL')
                order by name
                """).params(a.tenant(),dept).query(TeachingOption.class).list();
        var subjects=db.sql("""
                select o.id,o.section_id,o.faculty_id,concat(o.code,' · ',o.title) title
                from subject_offerings o join academic_units s on (s.tenant_id,s.id)=(o.tenant_id,o.section_id)
                join academic_units y on (y.tenant_id,y.id)=(s.tenant_id,s.parent_id)
                where o.tenant_id=? and o.department_id=? and o.archived_at is null
                  and o.semester=y.semester and o.academic_year=y.academic_year order by o.code
                """).params(a.tenant(),dept).query(TeachingSubject.class).list();
        return new TeachingOptions(sections,faculty,rooms,subjects);
    }

    Week week(WorkspaceAccess a, LocalDate start) {
        var departments=db.sql(DEPARTMENTS+" order by c.name,d.name").param(a.tenant()).query(TeachingDepartment.class)
                .list().stream().filter(d->manages(a,d.campusId(),d.id())).toList();
        var lessons=db.sql("""
                select t.id,t.department_id,d.name department,c.name campus,c.iana_zone zone,d.campus_id,
                    t.section_id,case when o.id is not null and o.semester=y.semester and o.academic_year=y.academic_year
                      and t.kind<>'EXAM' and lower(h.slot)<=now()
                       then case when a.submitted_at is not null then 'Submitted'
                                 when a.revision is not null then 'Resume draft' else 'Take attendance' end end attendance,
                """+SECTION+"""
                    as section,t.faculty_id,m.display_name faculty,r.name room,t.course,t.kind,
                    lower(h.slot) start_at,upper(h.slot) end_at,
                    (r.status<>'ACTIVE' or exists(select from resource_closures o
                     where o.tenant_id=h.tenant_id and o.resource_id=h.resource_id and o.id<>h.id
                     and o.restored_at is null and o.slot && h.slot)) disrupted,
                    exists(select from academic_enrolments e where e.tenant_id=t.tenant_id
                        and e.section_id=t.section_id and e.student_id=?) enrolled
                from teaching_sessions t
                left join subject_offerings o on (o.tenant_id,o.id,o.faculty_id)=(t.tenant_id,t.offering_id,t.faculty_id)
                  and o.archived_at is null
                left join attendance_sheets a on (a.tenant_id,a.session_id)=(t.tenant_id,t.id)
                join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                join resources r on (r.tenant_id,r.id)=(h.tenant_id,h.resource_id)
                join memberships m on (m.tenant_id,m.id)=(t.tenant_id,t.faculty_id)
                join departments d on (d.tenant_id,d.id)=(t.tenant_id,t.department_id)
                join campuses c on (c.tenant_id,c.id)=(d.tenant_id,d.campus_id)
                join academic_units s on (s.tenant_id,s.id)=(t.tenant_id,t.section_id)
                """+PARENTS+"""
                where t.tenant_id=? and h.restored_at is null
                and (lower(h.slot) at time zone c.iana_zone)::date between ? and ?
                order by start_at,course,t.id
                """).params(a.member(),a.tenant(),start,start.plusDays(6)).query((rs,n)->{
                    UUID campus=rs.getObject("campus_id",UUID.class), dept=rs.getObject("department_id",UUID.class);
                    UUID faculty=rs.getObject("faculty_id",UUID.class);
                    boolean manager=manages(a,campus,dept);
                    if (!manager && !(faculty.equals(a.member()) && a.can("FACULTY",campus,dept,null))
                            && !(rs.getBoolean("enrolled") && a.can("STUDENT",campus,dept,null))) return null;
                    return new Lesson(rs.getObject("id",UUID.class),dept,rs.getString("department"),rs.getString("campus"),
                        rs.getString("zone"),rs.getObject("section_id",UUID.class),rs.getString("section"),faculty,
                        rs.getString("faculty"),rs.getString("room"),rs.getString("course"),rs.getString("kind"),
                        rs.getObject("start_at",OffsetDateTime.class),rs.getObject("end_at",OffsetDateTime.class),
                        rs.getBoolean("disrupted"),manager,faculty.equals(a.member()) && a.can("FACULTY",campus,dept,null)
                            ?rs.getString("attendance"):null);
                }).list().stream().filter(java.util.Objects::nonNull).toList();
        return new Week(departments,lessons);
    }

    // Serialize cross-room faculty and section checks with the final workspace allocation.
    static void lock(JdbcClient db, UUID tenant) {
        db.sql("select pg_advisory_xact_lock(hashtextextended(?,14))").param(tenant.toString()).query((rs,n)->true).single();
    }

    private static OffsetDateTime at(LocalDate day, LocalTime time, ZoneId zone) {
        var local=day.atTime(time);
        var offsets=zone.getRules().getValidOffsets(local);
        if (offsets.size()!=1) throw invalid("Choose an unambiguous campus time on "+day+".");
        return local.atOffset(offsets.getFirst());
    }

    private static void requireOption(List<TeachingOption> values, UUID id, String label) {
        if (id==null || values.stream().noneMatch(v->v.id().equals(id)))
            throw invalid("Choose a current "+label+" in this department.");
    }

    int publish(WorkspaceAccess a, SessionEdit edit) {
        var dept=department(a,edit.departmentId());
        var zone=ZoneId.of(dept.zone());
        if (edit.kind()==null || !Set.of("CLASS","PRACTICAL","EXAM").contains(edit.kind()) ||
            edit.firstDate()==null || edit.startTime()==null || edit.endTime()==null ||
            !edit.endTime().isAfter(edit.startTime()) || edit.weeks()<1 || edit.weeks()>26)
            throw invalid("Choose a class type, a same-day interval and 1 to 26 weeks.");
        Set<LocalDate> skip=edit.skipDates()==null?Set.of():edit.skipDates();
        lock(db,a.tenant());
        if (db.sql("select exists(select from academic_departments where tenant_id=? and department_id=? and not active)")
                .params(a.tenant(),dept.id()).query(Boolean.class).single()) throw conflict("This department is closed.");
        var capacity=db.sql("select capacity from resources where tenant_id=? and department_id=? and id=? for update")
                .params(a.tenant(),dept.id(),edit.resourceId()).query(Long.class).optional().orElseThrow(WorkspaceAccess::notFound);
        var choices=options(a,dept.id());
        String course=edit.offeringId()==null ? required(edit.course(),120,"Course") :
                choices.subjects().stream().filter(s->s.id().equals(edit.offeringId()) &&
                    s.facultyId().equals(edit.facultyId()) && s.sectionId().equals(edit.sectionId()))
                .map(s->s.title().substring(0,Math.min(s.title().length(),120))).findFirst()
                .orElseThrow(()->invalid("The subject allocation changed. Choose the current section and instructor."));
        requireOption(choices.sections(),edit.sectionId(),"section");
        requireOption(choices.faculty(),edit.facultyId(),"faculty member");
        requireOption(choices.rooms(),edit.resourceId(),"room");
        long size=db.sql("select count(*) from academic_enrolments where tenant_id=? and section_id=?")
                .params(a.tenant(),edit.sectionId()).query(Long.class).single();
        if (size>capacity) throw conflict("This section has "+size+" students. Choose a larger room.");
        UUID series=UUID.randomUUID();
        int count=0;
        for(int i=0;i<edit.weeks();i++) {
            LocalDate day=edit.firstDate().plusWeeks(i);
            if(skip.contains(day)) continue;
            var start=at(day,edit.startTime(),zone);
            var end=at(day,edit.endTime(),zone);
            if(!start.isAfter(OffsetDateTime.now())) throw invalid("Choose a future class time.");
            var clash=db.sql("""
                    select reason from (
                        select 'Room already booked or closed' reason from resource_closures
                        where tenant_id=:tenant and resource_id=:room and restored_at is null and slot && tstzrange(:start,:end,'[)')
                        union all
                        select 'Faculty member or section already scheduled' from teaching_sessions t
                        join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                        where t.tenant_id=:tenant and (t.section_id=:section or t.faculty_id=:faculty)
                        and h.restored_at is null and h.slot && tstzrange(:start,:end,'[)')
                        union all
                        select 'Confirmed booking for this room, section or faculty member' from allocations x
                        join reservations b on (b.tenant_id,b.id)=(x.tenant_id,x.reservation_id)
                        join requests r on (r.tenant_id,r.id)=(b.tenant_id,b.request_id)
                        where x.tenant_id=:tenant and x.active and x.slot && tstzrange(:start,:end,'[)')
                        and (x.resource_id=:room or r.requester_id=:faculty or exists(
                            select from request_revisions p where p.tenant_id=r.tenant_id and p.request_id=r.id
                            and p.snapshot->'booking'->>'sectionId'=:section::text))
                    ) conflicts limit 1
                    """).param("tenant",a.tenant()).param("room",edit.resourceId()).param("section",edit.sectionId())
                    .param("faculty",edit.facultyId()).param("start",start).param("end",end).query(String.class).optional();
            if(clash.isPresent()) throw conflict(clash.get()+" on "+day+". No classes were added.");
            UUID hold=db.sql("""
                    insert into resource_closures(tenant_id,resource_id,slot,reason)
                    values (?,?,tstzrange(?,?,'[)'),'Scheduled teaching') returning id
                    """).params(a.tenant(),edit.resourceId(),start,end).query(UUID.class).single();
            db.sql("""
                    insert into teaching_sessions(tenant_id,department_id,section_id,faculty_id,closure_id,series_id,course,kind,offering_id)
                    values (?,?,?,?,?,?,?,?,?)
                    """).params(a.tenant(),dept.id(),edit.sectionId(),edit.facultyId(),hold,series,course,edit.kind(),edit.offeringId()).update();
            count++;
        }
        if(count==0 || count+skip.size()!=edit.weeks()) throw invalid("Select at least one class and skip only scheduled dates.");
        activity.audit(a,"TIMETABLE_PUBLISHED","TEACHING_SERIES",series,dept.campusId(),course+" · "+count+" sessions");
        activity.notify(a,edit.facultyId(),"Teaching assignment · "+course+" · "+count+" sessions");
        return count;
    }

    int cancel(WorkspaceAccess a, UUID id, boolean remaining) {
        lock(db,a.tenant());
        record Target(UUID departmentId, UUID seriesId, UUID facultyId, String course, OffsetDateTime startAt) {}
        Target t=db.sql("""
                select t.department_id,t.series_id,t.faculty_id,t.course,lower(h.slot) start_at from teaching_sessions t
                join resource_closures h on (h.tenant_id,h.id)=(t.tenant_id,t.closure_id)
                where t.tenant_id=? and t.id=? and h.restored_at is null and lower(h.slot)>now()
                """).params(a.tenant(),id).query(Target.class).optional().orElseThrow(WorkspaceAccess::notFound);
        var dept=department(a,t.departmentId());
        int count=db.sql("""
                update resource_closures h set restored_at=clock_timestamp() from teaching_sessions t
                where (h.tenant_id,h.id)=(t.tenant_id,t.closure_id) and t.tenant_id=? and t.series_id=?
                and (t.id=? or ?) and lower(h.slot)>=? and h.restored_at is null
                """).params(a.tenant(),t.seriesId(),id,remaining,t.startAt()).update();
        activity.audit(a,"TIMETABLE_CANCELLED","TEACHING_SESSION",id,dept.campusId(),t.course()+" · "+count+" sessions");
        activity.notify(a,t.facultyId(),"Teaching cancelled · "+t.course()+" · "+count+" sessions");
        return count;
    }
}
