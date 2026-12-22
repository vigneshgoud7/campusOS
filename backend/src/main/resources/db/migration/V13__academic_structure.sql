-- No seed rows. Colleges define their own hierarchy under existing departments.
CREATE TABLE academic_departments (
    tenant_id uuid NOT NULL,
    department_id uuid NOT NULL,
    code text NOT NULL CHECK (length(code) BETWEEN 1 AND 24),
    hod_id uuid,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id,department_id),
    UNIQUE (tenant_id,code),
    FOREIGN KEY (tenant_id,department_id) REFERENCES departments(tenant_id,id),
    FOREIGN KEY (tenant_id,hod_id) REFERENCES memberships(tenant_id,id)
);

CREATE TABLE academic_units (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    department_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('PROGRAMME','BRANCH','BATCH','SECTION')),
    parent_id uuid,
    parent_kind text GENERATED ALWAYS AS (
        CASE kind WHEN 'BRANCH' THEN 'PROGRAMME' WHEN 'BATCH' THEN 'BRANCH' WHEN 'SECTION' THEN 'BATCH' END
    ) STORED,
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    academic_year text,
    semester integer,
    advisor_id uuid,
    CHECK ((kind='PROGRAMME') = (parent_id IS NULL)),
    CHECK ((kind='BATCH' AND academic_year IS NOT NULL AND semester IS NOT NULL
            AND semester BETWEEN 1 AND 40 AND length(btrim(academic_year)) BETWEEN 1 AND 30)
        OR (kind<>'BATCH' AND academic_year IS NULL AND semester IS NULL)),
    CHECK (advisor_id IS NULL OR kind='SECTION'),
    UNIQUE (tenant_id,department_id,kind,id),
    FOREIGN KEY (tenant_id,department_id) REFERENCES departments(tenant_id,id),
    FOREIGN KEY (tenant_id,department_id,parent_kind,parent_id)
        REFERENCES academic_units(tenant_id,department_id,kind,id),
    FOREIGN KEY (tenant_id,advisor_id) REFERENCES memberships(tenant_id,id)
);
CREATE UNIQUE INDEX academic_siblings ON academic_units
    (tenant_id,department_id,parent_id,lower(name)) NULLS NOT DISTINCT;

-- One current section per student per department. Changes are retained in the admin audit.
CREATE TABLE academic_enrolments (
    tenant_id uuid NOT NULL,
    department_id uuid NOT NULL,
    student_id uuid NOT NULL,
    section_id uuid,
    section_kind text GENERATED ALWAYS AS ('SECTION'::text) STORED,
    PRIMARY KEY (tenant_id,department_id,student_id),
    FOREIGN KEY (tenant_id,student_id) REFERENCES memberships(tenant_id,id),
    FOREIGN KEY (tenant_id,department_id,section_kind,section_id)
        REFERENCES academic_units(tenant_id,department_id,kind,id)
);

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['academic_departments','academic_units','academic_enrolments'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant_boundary ON %I TO campusos_runtime
            USING (tenant_id=nullif(current_setting(''campusos.tenant_id'',true),'''')::uuid)
            WITH CHECK (tenant_id=nullif(current_setting(''campusos.tenant_id'',true),'''')::uuid)',t);
        EXECUTE format('GRANT SELECT,INSERT,UPDATE ON %I TO campusos_runtime',t);
    END LOOP;
END;
$$;
