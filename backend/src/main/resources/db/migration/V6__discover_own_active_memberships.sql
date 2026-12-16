-- The function owner can enumerate memberships to answer this single bootstrap
-- query. Direct access by campusos_runtime remains bound to V5 tenant RLS.
ALTER TABLE memberships ADD COLUMN valid_until timestamptz;
CREATE POLICY identity_lookup ON memberships FOR SELECT TO campusos_migrator USING (true);
CREATE POLICY identity_lookup ON institutions FOR SELECT TO campusos_migrator USING (true);

CREATE FUNCTION own_memberships(principal_issuer text, principal_subject text)
RETURNS TABLE (user_id uuid, institution_id uuid, institution_name text)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, "${flyway:defaultSchema}", pg_temp
AS $$
    SELECT u.id, i.id, i.name
    FROM users u
    LEFT JOIN (memberships m JOIN institutions i
               ON i.id = m.tenant_id AND i.status = 'ACTIVE')
      ON m.user_id = u.id AND m.status = 'ACTIVE' AND (m.valid_until IS NULL OR m.valid_until > now())
    WHERE u.enabled AND u.issuer = principal_issuer AND u.subject = principal_subject
    ORDER BY i.name, i.id
$$;
REVOKE ALL ON FUNCTION own_memberships(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION own_memberships(text, text) TO campusos_runtime;
