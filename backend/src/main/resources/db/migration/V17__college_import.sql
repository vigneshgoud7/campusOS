CREATE TABLE college_imports (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    batch_id uuid NOT NULL,
    invited_by uuid NOT NULL,
    issuer text NOT NULL,
    college_id text NOT NULL,
    full_name text NOT NULL,
    email text NOT NULL,
    role_code text NOT NULL CHECK(role_code IN ('STUDENT','FACULTY','HOD')),
    campus_id uuid NOT NULL,
    department_id uuid NOT NULL,
    section_id uuid,
    section_kind text GENERATED ALWAYS AS ('SECTION'::text) STORED,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL DEFAULT now()+interval '30 days',
    cancelled_at timestamptz,
    activated_at timestamptz,
    member_id uuid,
    CHECK ((role_code='STUDENT')=(section_id IS NOT NULL)),
    CHECK ((member_id IS NULL)=(activated_at IS NULL)),
    FOREIGN KEY (tenant_id,invited_by) REFERENCES memberships(tenant_id,id),
    FOREIGN KEY (tenant_id,member_id) REFERENCES memberships(tenant_id,id),
    FOREIGN KEY (tenant_id,campus_id) REFERENCES campuses(tenant_id,id),
    FOREIGN KEY (tenant_id,department_id) REFERENCES departments(tenant_id,id),
    FOREIGN KEY (tenant_id,department_id,section_kind,section_id)
        REFERENCES academic_units(tenant_id,department_id,kind,id)
);
CREATE UNIQUE INDEX import_email ON college_imports(tenant_id,email) WHERE cancelled_at IS NULL;
CREATE UNIQUE INDEX import_identifier ON college_imports(tenant_id,college_id) WHERE cancelled_at IS NULL;
CREATE INDEX import_pending ON college_imports(email,issuer) WHERE member_id IS NULL AND cancelled_at IS NULL;
ALTER TABLE college_imports ENABLE ROW LEVEL SECURITY;
ALTER TABLE college_imports FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_boundary ON college_imports TO campusos_runtime
    USING (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid)
    WITH CHECK (tenant_id=nullif(current_setting('campusos.tenant_id',true),'')::uuid);
CREATE POLICY discover_invitation ON college_imports FOR SELECT TO campusos_runtime
    USING (email=current_setting('campusos.verified_email',true)
       AND issuer=current_setting('campusos.login_issuer',true)
       AND member_id IS NULL AND cancelled_at IS NULL AND expires_at>now());
GRANT SELECT, INSERT ON college_imports TO campusos_runtime;
GRANT UPDATE(member_id,activated_at,cancelled_at) ON college_imports TO campusos_runtime;
