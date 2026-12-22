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

-- Seed workspace data once. IDs are stable so rerunning this job keeps edits and decisions.
INSERT INTO role_grants(id,tenant_id,membership_id,role_id,role_code,campus_id,valid_from)
SELECT g.id,m.tenant_id,m.id,r.id,r.code,c.id,now()
FROM (VALUES
    ('a5000000-0000-4000-8000-000000000001'::uuid,'alder-demo','STUDENT',NULL::text),
    ('a5000000-0000-4000-8000-000000000002','birch-demo','STUDENT',NULL),
    ('a5000000-0000-4000-8000-000000000003','alder-demo','TECHNICIAN','Alder North')
) g(id,slug,role,campus)
JOIN institutions i ON i.slug=g.slug
JOIN memberships m ON m.tenant_id=i.id AND m.user_id='a4000000-0000-4000-8000-000000000001'
JOIN roles r ON r.code=g.role
LEFT JOIN campuses c ON c.tenant_id=i.id AND c.name=g.campus
ON CONFLICT (id) DO NOTHING;

INSERT INTO resources(id,tenant_id,campus_id,type,name,capacity,status)
SELECT r.id,c.tenant_id,c.id,r.type,r.name,r.capacity,'ACTIVE'
FROM (VALUES
    ('a5000000-0000-4000-8000-000000000011'::uuid,'Alder North','LAB','Robotics Lab',24),
    ('a5000000-0000-4000-8000-000000000012','Alder North','ROOM','Innovation Studio',36),
    ('a5000000-0000-4000-8000-000000000013','Alder North','HALL','Alder Auditorium',180),
    ('a5000000-0000-4000-8000-000000000014','Alder North','EQUIPMENT','Media Equipment Kit',6),
    ('a5000000-0000-4000-8000-000000000015','Alder North','SPORTS','Indoor Training Court',40),
    ('a5000000-0000-4000-8000-000000000016','Birch Central','LAB','Computing Lab',32),
    ('a5000000-0000-4000-8000-000000000017','Birch West','ROOM','Birch Seminar Room',48)
) r(id,campus,type,name,capacity)
JOIN campuses c ON c.name=r.campus
JOIN institutions i ON i.id=c.tenant_id AND i.slug IN ('alder-demo','birch-demo')
ON CONFLICT (id) DO NOTHING;

INSERT INTO resource_policies(tenant_id,resource_id,revision,rules,effective_at)
SELECT tenant_id,id,1,'{}',now() FROM resources WHERE id IN (
    'a5000000-0000-4000-8000-000000000011','a5000000-0000-4000-8000-000000000012',
    'a5000000-0000-4000-8000-000000000013','a5000000-0000-4000-8000-000000000014',
    'a5000000-0000-4000-8000-000000000015','a5000000-0000-4000-8000-000000000016',
    'a5000000-0000-4000-8000-000000000017')
ON CONFLICT (tenant_id,resource_id,revision) DO NOTHING;

INSERT INTO workflow_definitions(id,tenant_id,name,draft_graph)
SELECT 'a5000000-0000-4000-8000-000000000021',id,'Campus request',
    '{"stages":[{"label":"Institution review","role":"INSTITUTION_ADMIN","scope":"INSTITUTION"}]}'::jsonb
FROM institutions WHERE slug='alder-demo'
ON CONFLICT (id) DO NOTHING;
INSERT INTO workflow_versions(id,tenant_id,definition_id,number,graph,publisher_id)
SELECT 'a5000000-0000-4000-8000-000000000022',d.tenant_id,d.id,1,d.draft_graph,m.id
FROM workflow_definitions d JOIN memberships m ON m.tenant_id=d.tenant_id
WHERE d.id='a5000000-0000-4000-8000-000000000021' AND m.user_id='a4000000-0000-4000-8000-000000000005'
ON CONFLICT (tenant_id,definition_id,number) DO NOTHING;

INSERT INTO requests(id,tenant_id,requester_id,workflow_version_id,state)
SELECT f.id,v.tenant_id,m.id,v.id,f.state
FROM (VALUES
    ('a5000000-0000-4000-8000-000000000031'::uuid,'IN_REVIEW'),
    ('a5000000-0000-4000-8000-000000000032','CONFIRMED')
) f(id,state)
CROSS JOIN workflow_versions v JOIN memberships m ON m.tenant_id=v.tenant_id
WHERE v.id='a5000000-0000-4000-8000-000000000022' AND m.user_id='a4000000-0000-4000-8000-000000000001'
ON CONFLICT (id) DO NOTHING;
INSERT INTO request_revisions(id,tenant_id,request_id,number,snapshot,submitted_at)
SELECT f.id,r.tenant_id,r.id,1,jsonb_build_object('title',f.title,'purpose',f.purpose),now()-f.age
FROM (VALUES
    ('a5000000-0000-4000-8000-000000000041'::uuid,'a5000000-0000-4000-8000-000000000031'::uuid,
     'Interdepartmental design workshop','Coordinate a workshop for the engineering and design societies.',interval '1 day'),
    ('a5000000-0000-4000-8000-000000000042','a5000000-0000-4000-8000-000000000032',
     'Robotics demonstration','Test the final semester demonstration in the robotics laboratory.',interval '3 days')
) f(id,request_id,title,purpose,age) JOIN requests r ON r.id=f.request_id
ON CONFLICT (id) DO NOTHING;
INSERT INTO workflow_instances(id,tenant_id,request_id,state)
SELECT f.id,r.tenant_id,r.id,f.state FROM (VALUES
    ('a5000000-0000-4000-8000-000000000051'::uuid,'a5000000-0000-4000-8000-000000000031'::uuid,'RUNNING'),
    ('a5000000-0000-4000-8000-000000000052','a5000000-0000-4000-8000-000000000032','COMPLETED')
) f(id,request_id,state) JOIN requests r ON r.id=f.request_id
ON CONFLICT (id) DO NOTHING;
INSERT INTO node_executions(id,tenant_id,request_id,instance_id,revision_id,node_key,attempt,state,evaluation)
SELECT 'a5000000-0000-4000-8000-000000000061',w.tenant_id,w.request_id,w.id,r.id,'review-0',1,'WAITING',
       '{"index":0,"label":"Institution review"}'
FROM workflow_instances w JOIN request_revisions r ON (r.tenant_id,r.request_id)=(w.tenant_id,w.request_id) AND r.number=1
WHERE w.id='a5000000-0000-4000-8000-000000000051'
ON CONFLICT (id) DO NOTHING;
INSERT INTO approval_tasks(id,tenant_id,execution_id,assignee_id,state)
SELECT 'a5000000-0000-4000-8000-000000000071',n.tenant_id,n.id,m.id,'PENDING'
FROM node_executions n JOIN memberships m ON m.tenant_id=n.tenant_id
WHERE n.id='a5000000-0000-4000-8000-000000000061' AND m.user_id='a4000000-0000-4000-8000-000000000005'
ON CONFLICT (id) DO NOTHING;
INSERT INTO reservations(id,tenant_id,request_id,resource_id,policy_id,requested_slot,state)
SELECT 'a5000000-0000-4000-8000-000000000081',r.tenant_id,r.id,p.resource_id,p.id,
    tstzrange(date_trunc('day',now())+interval '1 day 9 hours',date_trunc('day',now())+interval '1 day 11 hours','[)'),'CONFIRMED'
FROM requests r JOIN resource_policies p ON p.tenant_id=r.tenant_id AND p.revision=1
WHERE r.id='a5000000-0000-4000-8000-000000000032' AND p.resource_id='a5000000-0000-4000-8000-000000000011'
ON CONFLICT (id) DO NOTHING;
INSERT INTO allocations(id,tenant_id,reservation_id,resource_id,slot)
SELECT 'a5000000-0000-4000-8000-000000000091',tenant_id,id,resource_id,requested_slot FROM reservations
WHERE id='a5000000-0000-4000-8000-000000000081' AND state='CONFIRMED'
  AND NOT EXISTS (SELECT FROM allocations WHERE id='a5000000-0000-4000-8000-000000000091');

INSERT INTO maintenance_tickets(id,tenant_id,reporter_id,campus_id,resource_id,category,description,priority,severity,state)
SELECT 'a5000000-0000-4000-8000-000000000101',r.tenant_id,m.id,r.campus_id,r.id,
    'Replace auditorium projector','The main projector loses signal after warming up.','HIGH','MODERATE','OPEN'
FROM resources r JOIN memberships m ON m.tenant_id=r.tenant_id
WHERE r.id='a5000000-0000-4000-8000-000000000013' AND m.user_id='a4000000-0000-4000-8000-000000000001'
ON CONFLICT (id) DO NOTHING;

INSERT INTO audit_events(id,tenant_id,actor_id,action,target_kind,target_id,occurred_at,trace_id,changes)
SELECT f.id,r.tenant_id,r.requester_id,f.action,'REQUEST',r.id,
    p.submitted_at+f.delay,left(f.id::text,36),jsonb_build_object('label',p.snapshot->>'title','campusId',c.id)
FROM (VALUES
    ('a5000000-0000-4000-8000-000000000111'::uuid,'a5000000-0000-4000-8000-000000000031'::uuid,'REQUEST_SUBMITTED',interval '0 seconds'),
    ('a5000000-0000-4000-8000-000000000112','a5000000-0000-4000-8000-000000000032','REQUEST_SUBMITTED',interval '0 seconds'),
    ('a5000000-0000-4000-8000-000000000113','a5000000-0000-4000-8000-000000000032','REQUEST_CONFIRMED',interval '2 hours')
) f(id,request_id,action,delay) JOIN requests r ON r.id=f.request_id
JOIN request_revisions p ON (p.tenant_id,p.request_id)=(r.tenant_id,r.id) AND p.number=1
JOIN campuses c ON c.tenant_id=r.tenant_id AND c.name='Alder North'
ON CONFLICT (id) DO NOTHING;
\ir local-departments.sql
COMMIT;
