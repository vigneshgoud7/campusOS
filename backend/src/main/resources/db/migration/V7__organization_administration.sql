ALTER TABLE memberships ADD COLUMN home_campus_id uuid,
    ADD FOREIGN KEY (tenant_id, home_campus_id) REFERENCES campuses(tenant_id, id);
ALTER TABLE role_grants ADD COLUMN revoked_at timestamptz;
CREATE INDEX member_directory ON memberships(tenant_id, home_campus_id, display_name);
CREATE INDEX active_member_grants ON role_grants(tenant_id, membership_id) WHERE revoked_at IS NULL;

CREATE VIEW organization_units WITH (security_invoker = true) AS
    SELECT tenant_id,id,'CAMPUS'::text AS kind,name,NULL::uuid AS parent_id,id AS campus_id,iana_zone FROM campuses
    UNION ALL SELECT tenant_id,id,'DEPARTMENT',name,campus_id,campus_id,NULL FROM departments
    UNION ALL SELECT tenant_id,id,'CLUB',name,campus_id,campus_id,NULL FROM clubs
    UNION ALL SELECT l.tenant_id,l.id,'LABORATORY',l.name,l.department_id,d.campus_id,NULL
        FROM laboratories l JOIN departments d ON (d.tenant_id,d.id)=(l.tenant_id,l.department_id);
GRANT SELECT ON organization_units TO campusos_runtime;

-- Link an exact OIDC identity without exposing a searchable global user directory.
CREATE FUNCTION ensure_identity(principal_issuer text, principal_subject text) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, "${flyway:defaultSchema}", pg_temp AS $$
DECLARE result uuid;
BEGIN
    INSERT INTO users(issuer,subject) VALUES (principal_issuer,principal_subject)
        ON CONFLICT (issuer,subject) DO NOTHING;
    SELECT id INTO STRICT result FROM users WHERE issuer=principal_issuer AND subject=principal_subject;
    RETURN result;
END;
$$;
REVOKE ALL ON FUNCTION ensure_identity(text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ensure_identity(text,text) TO campusos_runtime;

INSERT INTO permissions(code) VALUES ('ADMIN_INSTITUTION'), ('ADMIN_CAMPUS');
INSERT INTO role_permissions(role_id,permission_id)
SELECT r.id,p.id FROM roles r JOIN permissions p ON
    (r.code='INSTITUTION_ADMIN' AND p.code='ADMIN_INSTITUTION') OR
    (r.code='CAMPUS_ADMIN' AND p.code='ADMIN_CAMPUS');
