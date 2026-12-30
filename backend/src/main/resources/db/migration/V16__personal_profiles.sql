CREATE TABLE personal_profiles (
    tenant_id uuid NOT NULL,
    member_id uuid NOT NULL,
    preferred_name varchar(80) NOT NULL,
    contact_email varchar(254) NOT NULL,
    phone varchar(32) NOT NULL,
    interests varchar(300) NOT NULL,
    revision integer NOT NULL DEFAULT 1 CHECK (revision > 0),
    PRIMARY KEY (tenant_id,member_id),
    FOREIGN KEY (tenant_id,member_id) REFERENCES memberships(tenant_id,id)
);
ALTER TABLE personal_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE personal_profiles FORCE ROW LEVEL SECURITY;
CREATE POLICY own_profile ON personal_profiles TO campusos_runtime
    USING (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid
       AND member_id=nullif(current_setting('campusos.profile_member',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid
       AND member_id=nullif(current_setting('campusos.profile_member',true),'')::uuid);
GRANT SELECT, INSERT ON personal_profiles TO campusos_runtime;
GRANT UPDATE(preferred_name,contact_email,phone,interests,revision) ON personal_profiles TO campusos_runtime;

-- Keep optional student-facing office details separate from private contacts.
CREATE TABLE faculty_availability (
    tenant_id uuid NOT NULL,
    member_id uuid NOT NULL,
    office varchar(100) NOT NULL,
    office_hours varchar(180) NOT NULL,
    share_with_classes boolean NOT NULL,
    PRIMARY KEY (tenant_id,member_id),
    FOREIGN KEY (tenant_id,member_id) REFERENCES memberships(tenant_id,id)
);
ALTER TABLE faculty_availability ENABLE ROW LEVEL SECURITY;
ALTER TABLE faculty_availability FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_boundary ON faculty_availability TO campusos_runtime
    USING (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid
       AND member_id=nullif(current_setting('campusos.profile_member',true),'')::uuid);
GRANT SELECT, INSERT ON faculty_availability TO campusos_runtime;
GRANT UPDATE(office,office_hours,share_with_classes) ON faculty_availability TO campusos_runtime;
