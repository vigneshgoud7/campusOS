CREATE TABLE subject_offerings (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    department_id uuid NOT NULL,
    section_id uuid NOT NULL,
    section_kind text GENERATED ALWAYS AS ('SECTION'::text) STORED,
    academic_year text NOT NULL,
    semester integer NOT NULL,
    code text NOT NULL CHECK (length(code) BETWEEN 1 AND 24),
    title text NOT NULL CHECK (length(title) BETWEEN 1 AND 120),
    faculty_id uuid NOT NULL,
    revision integer NOT NULL DEFAULT 1,
    archived_at timestamptz,
    FOREIGN KEY (tenant_id,department_id,section_kind,section_id)
        REFERENCES academic_units(tenant_id,department_id,kind,id),
    FOREIGN KEY (tenant_id,faculty_id) REFERENCES memberships(tenant_id,id)
);
CREATE UNIQUE INDEX current_subject ON subject_offerings(tenant_id,section_id,academic_year,semester,code)
    WHERE archived_at IS NULL;
CREATE INDEX instructor_subjects ON subject_offerings(tenant_id,faculty_id) WHERE archived_at IS NULL;
ALTER TABLE subject_offerings ENABLE ROW LEVEL SECURITY;
ALTER TABLE subject_offerings FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_boundary ON subject_offerings TO campusos_runtime
    USING (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid);
GRANT SELECT, INSERT ON subject_offerings TO campusos_runtime;
GRANT UPDATE (faculty_id,revision,archived_at) ON subject_offerings TO campusos_runtime;
