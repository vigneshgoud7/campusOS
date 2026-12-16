-- Optional local fixtures for the imported Keycloak development realm.
-- Reruns preserve subsequent membership revocations and institution changes.
BEGIN;
SET LOCAL search_path TO campusos, pg_catalog;
INSERT INTO users (id, issuer, subject) VALUES
    ('a4000000-0000-4000-8000-000000000001', 'http://127.0.0.1:18080/auth/realms/campusos-dev',
     '0e36dc90-8cb0-4c38-8a12-0032464a1001')
ON CONFLICT (id) DO NOTHING;
INSERT INTO institutions (id, slug, name, status) VALUES
    ('a4000000-0000-4000-8000-000000000011', 'alder-demo', 'Alder Institute', 'ACTIVE'),
    ('a4000000-0000-4000-8000-000000000012', 'birch-demo', 'Birch College', 'ACTIVE'),
    ('a4000000-0000-4000-8000-000000000013', 'cedar-demo', 'Cedar Academy', 'ACTIVE')
ON CONFLICT (id) DO NOTHING;
INSERT INTO memberships (tenant_id, user_id, display_name, status)
SELECT id, 'a4000000-0000-4000-8000-000000000001', 'Local Probe', 'ACTIVE'
FROM institutions WHERE id IN ('a4000000-0000-4000-8000-000000000011', 'a4000000-0000-4000-8000-000000000012')
ON CONFLICT (tenant_id, user_id) DO NOTHING;
INSERT INTO campuses (tenant_id, name, iana_zone) VALUES
    ('a4000000-0000-4000-8000-000000000011', 'Alder North', 'Asia/Kolkata'),
    ('a4000000-0000-4000-8000-000000000012', 'Birch Central', 'Asia/Kolkata'),
    ('a4000000-0000-4000-8000-000000000013', 'Cedar East', 'Asia/Kolkata')
ON CONFLICT (tenant_id, name) DO NOTHING;
COMMIT;
