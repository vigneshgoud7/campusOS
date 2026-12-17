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
INSERT INTO campuses(tenant_id,name,iana_zone) VALUES
    ('a4000000-0000-4000-8000-000000000012','Birch West','Asia/Kolkata')
ON CONFLICT (tenant_id,name) DO NOTHING;
INSERT INTO users(id,issuer,subject) VALUES
    ('a4000000-0000-4000-8000-000000000005','http://127.0.0.1:18080/auth/realms/campusos-dev','0e36dc90-8cb0-4c38-8a12-0032464a1005')
ON CONFLICT (id) DO NOTHING;
INSERT INTO memberships(tenant_id,user_id,display_name,status)
SELECT id,'a4000000-0000-4000-8000-000000000005','Local Administrator','ACTIVE'
FROM institutions WHERE slug IN ('alder-demo','birch-demo')
ON CONFLICT (tenant_id,user_id) DO NOTHING;
INSERT INTO role_grants(id,tenant_id,membership_id,role_id,role_code,campus_id,valid_from,valid_until)
SELECT x.id,m.tenant_id,m.id,r.id,r.code,c.id,now(),x.until
FROM (VALUES
    ('a4000000-0000-4000-8000-000000000051'::uuid,'alder-demo','INSTITUTION_ADMIN',NULL::text,NULL::timestamptz),
    ('a4000000-0000-4000-8000-000000000052','birch-demo','CAMPUS_ADMIN','Birch Central',now()+interval '90 days')
) AS x(id,slug,role,campus,until)
JOIN institutions i ON i.slug=x.slug
JOIN memberships m ON m.tenant_id=i.id AND m.user_id='a4000000-0000-4000-8000-000000000005'
JOIN roles r ON r.code=x.role
LEFT JOIN campuses c ON c.tenant_id=i.id AND c.name=x.campus
ON CONFLICT (id) DO NOTHING;
COMMIT;
