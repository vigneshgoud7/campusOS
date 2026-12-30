-- A scheduled class uses the same resource calendar lock as booking allocations.
-- The linked interval is a room hold, with no maintenance ticket attached.
CREATE TABLE teaching_sessions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    department_id uuid NOT NULL,
    section_id uuid NOT NULL,
    section_kind text GENERATED ALWAYS AS ('SECTION'::text) STORED,
    faculty_id uuid NOT NULL,
    closure_id uuid NOT NULL,
    series_id uuid NOT NULL,
    course text NOT NULL CHECK (length(btrim(course)) BETWEEN 1 AND 120),
    kind text NOT NULL CHECK (kind IN ('CLASS','PRACTICAL','EXAM')),
    UNIQUE (tenant_id,closure_id),
    FOREIGN KEY (tenant_id,department_id,section_kind,section_id)
        REFERENCES academic_units(tenant_id,department_id,kind,id),
    FOREIGN KEY (tenant_id,faculty_id) REFERENCES memberships(tenant_id,id),
    FOREIGN KEY (tenant_id,closure_id) REFERENCES resource_closures(tenant_id,id)
);
CREATE INDEX timetable_section ON teaching_sessions(tenant_id,section_id);
CREATE INDEX timetable_faculty ON teaching_sessions(tenant_id,faculty_id);
CREATE INDEX timetable_series ON teaching_sessions(tenant_id,series_id);
ALTER TABLE teaching_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching_sessions FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_boundary ON teaching_sessions TO campusos_runtime
    USING (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid);
GRANT SELECT, INSERT ON teaching_sessions TO campusos_runtime;
