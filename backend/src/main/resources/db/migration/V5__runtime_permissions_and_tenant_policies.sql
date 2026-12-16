-- Grant access only after all constraints are installed. New tables require an
-- explicit decision in a later migration before the runtime role can use them.
GRANT USAGE ON SCHEMA "${flyway:defaultSchema}" TO campusos_runtime;
GRANT SELECT ON roles, permissions, role_permissions TO campusos_runtime;

ALTER TABLE institutions ENABLE ROW LEVEL SECURITY;
ALTER TABLE institutions FORCE ROW LEVEL SECURITY;
CREATE POLICY selected_institution ON institutions FOR SELECT TO campusos_runtime
    USING (id = nullif(current_setting('campusos.tenant_id', true), '')::uuid);
GRANT SELECT ON institutions TO campusos_runtime;

DO $$
DECLARE
    scoped_table text;
BEGIN
    FOREACH scoped_table IN ARRAY ARRAY[
        'campuses', 'departments', 'clubs', 'laboratories', 'memberships', 'role_grants',
        'workflow_definitions', 'workflow_versions', 'requests', 'request_revisions',
        'workflow_instances', 'node_executions', 'approval_tasks', 'decisions',
        'resources', 'resource_policies', 'reservations', 'allocations', 'custody_events',
        'maintenance_tickets', 'ticket_events', 'resource_closures', 'documents',
        'upload_intents', 'notifications', 'deliveries', 'audit_events', 'outbox_events',
        'processed_events', 'scheduled_jobs', 'report_runs', 'idempotency_records'
    ] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', scoped_table);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', scoped_table);
        EXECUTE format(
            'CREATE POLICY tenant_boundary ON %I TO campusos_runtime
             USING (tenant_id = nullif(current_setting(''campusos.tenant_id'', true), '''')::uuid)
             WITH CHECK (tenant_id = nullif(current_setting(''campusos.tenant_id'', true), '''')::uuid)',
            scoped_table);
        EXECUTE format('GRANT SELECT, INSERT ON %I TO campusos_runtime', scoped_table);
    END LOOP;
END;
$$;

GRANT UPDATE ON campuses, departments, clubs, laboratories, memberships, role_grants,
    resources, workflow_definitions, workflow_instances, node_executions, approval_tasks,
    maintenance_tickets, documents, upload_intents, deliveries, outbox_events,
    scheduled_jobs, report_runs, idempotency_records TO campusos_runtime;
GRANT UPDATE (state, version) ON requests, reservations TO campusos_runtime;
GRANT UPDATE (active) ON allocations TO campusos_runtime;
GRANT UPDATE (slot, reason) ON resource_closures TO campusos_runtime;
GRANT UPDATE (read_at) ON notifications TO campusos_runtime;
