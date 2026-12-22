-- Included in the local fixture transaction after the existing Alder accounts and resources.
-- Fail the transaction if the demo campus or publisher cannot be resolved.
DO $demo$
DECLARE
    alder constant uuid := 'a4000000-0000-4000-8000-000000000011';
    north uuid;
    publisher uuid;
    demo_issuer text;
    cse uuid;
    ece uuid;
    technical_club uuid;
    lab_workflow constant uuid := 'a6000000-0000-4000-8000-000000000001';
    faculty_route constant uuid := 'a6000000-0000-4000-8000-000000000002';
    campus_route constant uuid := 'a6000000-0000-4000-8000-000000000003';
    room_route constant uuid := 'a6000000-0000-4000-8000-000000000004';
    institution_route constant uuid := 'a5000000-0000-4000-8000-000000000021';
    stages constant jsonb := '{"stages":[
        {"label":"Faculty review","role":"FACULTY","scope":"DEPARTMENT"},
        {"label":"HOD review","role":"HOD","scope":"DEPARTMENT"}
    ]}';
BEGIN
    SELECT id INTO STRICT north FROM campuses WHERE tenant_id=alder AND name='Alder North';
    SELECT m.id,u.issuer INTO STRICT publisher,demo_issuer
    FROM memberships m JOIN users u ON u.id=m.user_id
    WHERE m.tenant_id=alder AND u.id='a4000000-0000-4000-8000-000000000005';

    INSERT INTO departments(tenant_id,campus_id,name)
    VALUES (alder,north,'CSE'),(alder,north,'ECE'),(alder,north,'Facilities')
    ON CONFLICT (tenant_id,campus_id,name) DO NOTHING;
    SELECT id INTO STRICT cse FROM departments WHERE tenant_id=alder AND campus_id=north AND name='CSE';
    SELECT id INTO STRICT ece FROM departments WHERE tenant_id=alder AND campus_id=north AND name='ECE';
    INSERT INTO clubs(tenant_id,campus_id,name) VALUES (alder,north,'Technical Club')
    ON CONFLICT (tenant_id,campus_id,name) DO NOTHING;
    SELECT id INTO STRICT technical_club FROM clubs WHERE tenant_id=alder AND campus_id=north AND name='Technical Club';

    -- The numeric suffix matches the Keycloak subject and is also the stable grant key.
    CREATE TEMP TABLE demo_people (
        suffix text PRIMARY KEY, display_name text, role_code text, scope text,
        subject text GENERATED ALWAYS AS ('0e36dc90-8cb0-4c38-8a12-0032464a'||suffix) STORED
    ) ON COMMIT DROP;
    INSERT INTO demo_people(suffix,display_name,role_code,scope) VALUES
        ('1101','Asha Rao','STUDENT','CSE'),
        ('1102','Kabir Sen','STUDENT','CSE'),
        ('1103','Meera Shah','FACULTY','CSE'),
        ('1104','Ravi Iyer','HOD','CSE'),
        ('1105','Neha Jain','CLUB_ORGANIZER','CLUB'),
        ('1106','Arjun Das','RESOURCE_MANAGER','CSE'),
        ('1107','Diya Verma','FACILITIES_DISPATCHER','CAMPUS'),
        ('1108','Ishan Patel','TECHNICIAN','CAMPUS'),
        ('1109','Sara Khan','AUDITOR','CAMPUS'),
        ('1110','Kiran Roy','CAMPUS_ADMIN','CAMPUS');

    INSERT INTO users(issuer,subject)
    SELECT demo_issuer,subject FROM demo_people ON CONFLICT (issuer,subject) DO NOTHING;

    INSERT INTO memberships(tenant_id,user_id,display_name,status,home_campus_id)
    SELECT alder,u.id,p.display_name,'ACTIVE',north FROM demo_people p
    JOIN users u ON u.subject=p.subject AND u.issuer=demo_issuer
    ON CONFLICT (tenant_id,user_id) DO NOTHING;

    INSERT INTO role_grants(id,tenant_id,membership_id,role_id,role_code,campus_id,department_id,club_id,valid_from)
    SELECT ('a6000000-0000-4000-8000-00000000'||p.suffix)::uuid,alder,m.id,r.id,r.code,
        CASE WHEN p.scope='CAMPUS' THEN north END,
        CASE WHEN p.scope='CSE' THEN cse END,
        CASE WHEN p.scope='CLUB' THEN technical_club END,now()
    FROM demo_people p JOIN roles r ON r.code=p.role_code
    JOIN users u ON u.subject=p.subject AND u.issuer=demo_issuer
    JOIN memberships m ON m.tenant_id=alder AND m.user_id=u.id
    ON CONFLICT (id) DO NOTHING;

    INSERT INTO laboratories(tenant_id,department_id,name)
    VALUES (alder,cse,'Robotics Lab'),(alder,cse,'Computer Lab'),(alder,ece,'Electronics Lab')
    ON CONFLICT (tenant_id,department_id,name) DO NOTHING;

    INSERT INTO resources(id,tenant_id,campus_id,department_id,laboratory_id,type,name,capacity,status)
    SELECT f.id,alder,north,l.department_id,l.id,'LAB',l.name,30,'ACTIVE'
    FROM (VALUES
        ('a6000000-0000-4000-8000-000000000011'::uuid,cse,'Computer Lab'),
        ('a6000000-0000-4000-8000-000000000012'::uuid,ece,'Electronics Lab')
    ) f(id,department_id,name)
    JOIN laboratories l ON l.tenant_id=alder AND l.department_id=f.department_id AND l.name=f.name
    ON CONFLICT (id) DO NOTHING;

    -- Upgrade only the unassigned demo lab. Keep its original ID and all existing bookings.
    UPDATE resources r SET department_id=cse,laboratory_id=l.id,version=r.version+1
    FROM laboratories l
    WHERE r.id='a5000000-0000-4000-8000-000000000011' AND r.tenant_id=alder AND r.campus_id=north
      AND r.department_id IS NULL AND r.type='LAB'
      AND l.tenant_id=alder AND l.department_id=cse AND l.name='Robotics Lab';

    INSERT INTO workflow_definitions(id,tenant_id,department_id,name,draft_graph)
    VALUES (lab_workflow,alder,cse,'CSE lab booking',stages) ON CONFLICT (id) DO NOTHING;
    INSERT INTO workflow_versions(tenant_id,definition_id,number,graph,publisher_id)
    VALUES (alder,lab_workflow,1,stages,publisher) ON CONFLICT (tenant_id,definition_id,number) DO NOTHING;

    -- Revision 1 of the original Robotics Lab is an empty policy. Preserve any newer policy.
    INSERT INTO resource_policies(tenant_id,resource_id,revision,rules,effective_at)
    SELECT alder,r.id,CASE WHEN previous.id IS NULL THEN 1 ELSE 2 END,
           jsonb_build_object('workspaceWorkflowId',lab_workflow),now()
    FROM resources r LEFT JOIN resource_policies previous
         ON previous.tenant_id=r.tenant_id AND previous.resource_id=r.id AND previous.revision=1
    WHERE r.tenant_id=alder AND r.department_id=cse AND (
        (r.id='a5000000-0000-4000-8000-000000000011' AND previous.rules='{}'::jsonb)
        OR (r.id='a6000000-0000-4000-8000-000000000011' AND previous.id IS NULL))
    ON CONFLICT (tenant_id,resource_id,revision) DO NOTHING;

    INSERT INTO resource_policies(tenant_id,resource_id,revision,rules,effective_at)
    VALUES (alder,'a6000000-0000-4000-8000-000000000012',1,'{}',now())
    ON CONFLICT (tenant_id,resource_id,revision) DO NOTHING;

    INSERT INTO resources(id,tenant_id,campus_id,department_id,type,name,capacity,status)
    VALUES ('a6000000-0000-4000-8000-000000000013',alder,north,cse,'ROOM','CSE Exam Room 101',60,'ACTIVE')
    ON CONFLICT (id) DO NOTHING;

    INSERT INTO workflow_definitions(id,tenant_id,department_id,name,draft_graph) VALUES
        (faculty_route,alder,cse,'CSE faculty booking',
         '{"stages":[{"label":"HOD review","role":"HOD","scope":"DEPARTMENT"}]}'),
        (room_route,alder,cse,'CSE classroom booking',stages),
        (campus_route,alder,NULL,'Campus facility booking',
         '{"stages":[{"label":"Campus review","role":"CAMPUS_ADMIN","scope":"CAMPUS"}]}')
    ON CONFLICT (id) DO NOTHING;
    INSERT INTO workflow_versions(tenant_id,definition_id,number,graph,publisher_id)
    SELECT alder,id,1,draft_graph,publisher FROM workflow_definitions
    WHERE tenant_id=alder AND id IN (faculty_route,room_route,campus_route)
    ON CONFLICT (tenant_id,definition_id,number) DO NOTHING;

    -- Upgrade only known fixture policies. Existing reservations retain their original versions.
    INSERT INTO resource_policies(tenant_id,resource_id,revision,rules,effective_at)
    SELECT alder,r.id,coalesce(p.revision,0)+1,
        jsonb_build_object('bookingOnly',true,'adminWorkflowId',institution_route) ||
        CASE WHEN r.department_id=cse THEN jsonb_build_object(
             'workspaceWorkflowId',CASE WHEN r.type='ROOM' THEN room_route ELSE lab_workflow END,
             'facultyWorkflowId',faculty_route,'hodWorkflowId',campus_route)
        ELSE jsonb_build_object('workspaceWorkflowId',campus_route) END,now()
    FROM resources r LEFT JOIN LATERAL (
        SELECT revision,rules FROM resource_policies
        WHERE tenant_id=r.tenant_id AND resource_id=r.id ORDER BY revision DESC LIMIT 1
    ) p ON true
    WHERE r.tenant_id=alder AND r.campus_id=north AND (
        (r.department_id=cse AND (
            (r.id='a6000000-0000-4000-8000-000000000013' AND p.revision IS NULL)
            OR (r.id IN ('a5000000-0000-4000-8000-000000000011','a6000000-0000-4000-8000-000000000011')
                AND p.rules=jsonb_build_object('workspaceWorkflowId',lab_workflow))))
        OR (p.revision=1 AND p.rules='{}'::jsonb AND r.id IN (
            'a6000000-0000-4000-8000-000000000012','a5000000-0000-4000-8000-000000000012',
            'a5000000-0000-4000-8000-000000000013','a5000000-0000-4000-8000-000000000014',
            'a5000000-0000-4000-8000-000000000015')))
    ON CONFLICT (tenant_id,resource_id,revision) DO NOTHING;
END
$demo$;
