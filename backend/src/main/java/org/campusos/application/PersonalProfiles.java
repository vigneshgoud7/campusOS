package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class PersonalProfiles {
    private final JdbcClient db;
    private final WorkspaceActivity activity;

    PersonalProfiles(JdbcClient db, WorkspaceActivity activity) {
        this.db=db;
        this.activity=activity;
    }

    record PersonalDetails(int revision,String preferredName,String contactEmail,String phone,String interests,
                           String office,String officeHours,boolean shareWithClasses) {}
    record ProfileSection(String department,String section,String academicYear,int semester,String advisor) {}
    record CollegeProfile(PersonalDetails details,String campus,List<String> departments,List<ProfileSection> sections,String collegeId) {}

    private void bind(WorkspaceAccess a) {
        if (!a.has("STUDENT","FACULTY","HOD")) throw forbidden();
        db.sql("select set_config('campusos.profile_member',?,true)").param(a.member().toString()).query(String.class).single();
    }

    CollegeProfile read(WorkspaceAccess a) {
        bind(a);
        var details=db.sql("""
                select p.revision,p.preferred_name,p.contact_email,p.phone,p.interests,
                  coalesce(f.office,'') office,coalesce(f.office_hours,'') office_hours,
                  coalesce(f.share_with_classes,false) share_with_classes
                from personal_profiles p left join faculty_availability f
                  on (f.tenant_id,f.member_id)=(p.tenant_id,p.member_id) and ?
                where p.tenant_id=? and p.member_id=?
                """).params(a.has("FACULTY"),a.tenant(),a.member()).query(PersonalDetails.class)
                .optional().orElse(new PersonalDetails(0,"","","","","","",false));
        String campus=db.sql("""
                select c.name from memberships m join campuses c on (c.tenant_id,c.id)=(m.tenant_id,m.home_campus_id)
                where m.tenant_id=? and m.id=?
                """).params(a.tenant(),a.member()).query(String.class).optional().orElse("");
        var departments=db.sql("""
                select distinct d.name from role_grants g join departments d
                on (d.tenant_id,d.id)=(g.tenant_id,g.department_id)
                where g.tenant_id=? and g.membership_id=? and g.role_code in ('STUDENT','FACULTY','HOD')
                and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
                order by d.name
                """).params(a.tenant(),a.member()).query(String.class).list();
        var sections=db.sql("""
                select d.id,d.campus_id,d.name department,y.academic_year,y.semester,advisor.display_name advisor,
                """+Timetable.SECTION+"""
                as section from academic_enrolments e
                join departments d on (d.tenant_id,d.id)=(e.tenant_id,e.department_id)
                join academic_units s on (s.tenant_id,s.id)=(e.tenant_id,e.section_id)
                left join memberships advisor on (advisor.tenant_id,advisor.id)=(s.tenant_id,s.advisor_id)
                """+Timetable.PARENTS+"""
                where e.tenant_id=? and e.student_id=? order by d.name
                """).params(a.tenant(),a.member()).query((rs,i)->{
                    if (!a.can("STUDENT",rs.getObject("campus_id",UUID.class),rs.getObject("id",UUID.class),null)) return null;
                    return new ProfileSection(rs.getString("department"),rs.getString("section"),rs.getString("academic_year"),
                            rs.getInt("semester"),rs.getString("advisor"));
                }).list().stream().filter(java.util.Objects::nonNull).toList();
        String collegeId=db.sql("select college_id from college_imports where tenant_id=? and member_id=?")
                .params(a.tenant(),a.member()).query(String.class).optional().orElse("");
        return new CollegeProfile(details,campus,departments,sections,collegeId);
    }

    private String clean(String input,int limit,String label) {
        String value=input==null?"":input.strip();
        if (value.length()>limit || value.codePoints().anyMatch(Character::isISOControl))
            throw invalid(label+" must be a single line of up to "+limit+" characters.");
        return value;
    }

    CollegeProfile save(WorkspaceAccess a,PersonalDetails edit) {
        bind(a);
        String name=clean(edit.preferredName(),80,"Preferred name");
        String email=clean(edit.contactEmail(),254,"Email");
        String phone=clean(edit.phone(),32,"Phone");
        String interests=clean(edit.interests(),300,"Interests");
        String office=clean(edit.office(),100,"Office");
        String hours=clean(edit.officeHours(),180,"Office hours");
        if (!email.isEmpty() && !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))
            throw invalid("Enter a valid contact email.");
        if (!phone.isEmpty() && (!phone.matches("\\+?[0-9 ()-]+") || !phone.replaceAll("\\D","").matches("[0-9]{7,15}")))
            throw invalid("Enter a phone number with 7 to 15 digits.");
        if (!a.has("FACULTY") && (edit.shareWithClasses() || !office.isEmpty() || !hours.isEmpty())) throw forbidden();
        if (edit.shareWithClasses() && hours.isEmpty()) throw invalid("Enter office hours before sharing them.");
        int changed=edit.revision()==0 ? db.sql("""
                insert into personal_profiles(tenant_id,member_id,preferred_name,contact_email,phone,interests)
                values (?,?,?,?,?,?) on conflict do nothing
                """).params(a.tenant(),a.member(),name,email,phone,interests).update()
                : db.sql("""
                update personal_profiles set preferred_name=?,contact_email=?,phone=?,interests=?,revision=revision+1
                where tenant_id=? and member_id=? and revision=?
                """).params(name,email,phone,interests,a.tenant(),a.member(),edit.revision()).update();
        if (changed!=1) throw conflict("Your profile changed in another tab. Reopen your profile before saving.");
        if (a.has("FACULTY")) {
            db.sql("""
                    insert into faculty_availability(tenant_id,member_id,office,office_hours,share_with_classes)
                    values (?,?,?,?,?) on conflict (tenant_id,member_id) do update
                    set office=excluded.office,office_hours=excluded.office_hours,share_with_classes=excluded.share_with_classes
                    """).params(a.tenant(),a.member(),office,hours,edit.shareWithClasses()).update();
        }
        activity.audit(a,"PROFILE_UPDATED","MEMBERSHIP",a.member(),null,"Personal profile updated");
        return read(a);
    }
}
