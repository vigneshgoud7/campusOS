ALTER TABLE maintenance_tickets ADD COLUMN escalated_at timestamptz;
ALTER TABLE resource_closures ADD COLUMN restored_at timestamptz;
ALTER TABLE ticket_events ADD COLUMN seq bigint GENERATED ALWAYS AS IDENTITY;
ALTER TABLE ticket_events ALTER COLUMN occurred_at SET DEFAULT clock_timestamp();
GRANT UPDATE (slot, reason, restored_at) ON resource_closures TO campusos_runtime;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA "${flyway:defaultSchema}" TO campusos_runtime;

CREATE INDEX ticket_assignee ON maintenance_tickets (tenant_id, assignee_id, state, due_at, id);
CREATE INDEX ticket_history ON ticket_events (tenant_id, ticket_id, seq);
CREATE INDEX closure_ticket ON resource_closures (tenant_id, ticket_id) WHERE restored_at IS NULL;

CREATE OR REPLACE FUNCTION guard_calendar_write() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND (NEW.tenant_id, NEW.resource_id) IS DISTINCT FROM
                            (OLD.tenant_id, OLD.resource_id) THEN
        RAISE EXCEPTION 'Calendar entries cannot move between resources' USING ERRCODE = '23514';
    END IF;

    UPDATE resources SET availability_revision = availability_revision + 1
        WHERE tenant_id = NEW.tenant_id AND id = NEW.resource_id;

    IF TG_TABLE_NAME = 'allocations' THEN
        IF NEW.active AND EXISTS (SELECT 1 FROM resource_closures
                WHERE tenant_id = NEW.tenant_id AND resource_id = NEW.resource_id
                  AND restored_at IS NULL AND slot && NEW.slot) THEN
            RAISE EXCEPTION 'Resource closed for this interval'
                USING ERRCODE = '23P01', CONSTRAINT = 'closed_resource_interval';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
