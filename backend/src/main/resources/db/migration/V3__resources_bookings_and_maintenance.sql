-- Keep booking and closure ranges in UTC instants with [start,end) boundaries.
CREATE DOMAIN booking_interval AS tstzrange CHECK (
    NOT isempty(VALUE) AND lower_inc(VALUE) AND NOT upper_inc(VALUE)
    AND NOT lower_inf(VALUE) AND NOT upper_inf(VALUE)
    AND isfinite(lower(VALUE)) AND isfinite(upper(VALUE))
);
CREATE TABLE resources (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    campus_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, campus_id) REFERENCES campuses (tenant_id, id),
    department_id uuid,
    laboratory_id uuid,
    manager_id uuid,
    FOREIGN KEY (tenant_id, manager_id) REFERENCES memberships (tenant_id, id),
    type text NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    capacity bigint NOT NULL CHECK (capacity > 0),
    status text NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE', 'RETIRED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    availability_revision bigint NOT NULL DEFAULT 0,
    FOREIGN KEY (tenant_id, campus_id, department_id) REFERENCES departments(tenant_id, campus_id, id),
    CHECK (laboratory_id IS NULL OR department_id IS NOT NULL),
    FOREIGN KEY (tenant_id, department_id, laboratory_id) REFERENCES laboratories(tenant_id, department_id, id),
    UNIQUE (tenant_id, campus_id, id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE resource_policies (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    resource_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, resource_id) REFERENCES resources (tenant_id, id),
    revision bigint NOT NULL CHECK (revision > 0),
    rules jsonb NOT NULL,
    effective_at timestamptz NOT NULL,
    UNIQUE (tenant_id, resource_id, revision),
    UNIQUE (tenant_id, resource_id, id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE reservations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    request_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, request_id) REFERENCES requests (tenant_id, id),
    resource_id uuid NOT NULL,
    policy_id uuid NOT NULL,
    requested_slot booking_interval NOT NULL,
    state text NOT NULL CHECK (state IN ('REQUESTED', 'IN_REVIEW', 'APPROVAL_COMPLETE', 'CONFIRMED', 'CONFLICT', 'CANCELLED', 'REJECTED', 'CHECKED_IN', 'CHECKED_OUT', 'COMPLETED', 'EXPIRED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    FOREIGN KEY (tenant_id, resource_id, policy_id) REFERENCES resource_policies(tenant_id, resource_id, id),
    UNIQUE (tenant_id, request_id),
    UNIQUE (tenant_id, resource_id, id, requested_slot),
    UNIQUE (tenant_id, id)
);

CREATE TABLE allocations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    reservation_id uuid NOT NULL,
    resource_id uuid NOT NULL,
    slot booking_interval NOT NULL,
    active boolean NOT NULL DEFAULT true,
    FOREIGN KEY (tenant_id, resource_id, reservation_id, slot) REFERENCES reservations(tenant_id, resource_id, id, requested_slot),
    CONSTRAINT exclusive_resource_allocation EXCLUDE USING gist
            (tenant_id WITH =, resource_id WITH =, slot WITH &&) WHERE (active),
    UNIQUE (tenant_id, id)
);

CREATE UNIQUE INDEX one_active_allocation ON allocations (tenant_id, reservation_id) WHERE active;
CREATE TABLE custody_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    reservation_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, reservation_id) REFERENCES reservations (tenant_id, id),
    actor_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, actor_id) REFERENCES memberships (tenant_id, id),
    action text NOT NULL CHECK (action IN ('CHECK_OUT', 'CHECK_IN', 'DAMAGE')),
    occurred_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);

CREATE TYPE ticket_state AS ENUM
    ('OPEN', 'TRIAGED', 'ASSIGNED', 'IN_PROGRESS', 'RESOLVED', 'CLOSED', 'REOPENED', 'CANCELLED');
CREATE TABLE maintenance_tickets (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    reporter_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, reporter_id) REFERENCES memberships (tenant_id, id),
    campus_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, campus_id) REFERENCES campuses (tenant_id, id),
    resource_id uuid,
    location text,
    category text NOT NULL,
    description text NOT NULL,
    priority text NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
    severity text NOT NULL CHECK (severity IN ('LOW', 'MODERATE', 'HIGH', 'CRITICAL')),
    assignee_id uuid,
    FOREIGN KEY (tenant_id, assignee_id) REFERENCES memberships (tenant_id, id),
    due_at timestamptz,
    state ticket_state NOT NULL,
    resolution_notes text,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    FOREIGN KEY (tenant_id, campus_id, resource_id) REFERENCES resources(tenant_id, campus_id, id),
    CHECK (resource_id IS NOT NULL OR coalesce(btrim(location), '') <> ''),
    CHECK (state NOT IN ('ASSIGNED', 'IN_PROGRESS') OR assignee_id IS NOT NULL),
    CHECK (state NOT IN ('RESOLVED', 'CLOSED') OR coalesce(btrim(resolution_notes), '') <> ''),
    UNIQUE (tenant_id, id)
);

CREATE TABLE ticket_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    ticket_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, ticket_id) REFERENCES maintenance_tickets (tenant_id, id),
    actor_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, actor_id) REFERENCES memberships (tenant_id, id),
    from_state ticket_state,
    to_state ticket_state NOT NULL,
    notes text,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);

CREATE TABLE resource_closures (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    resource_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, resource_id) REFERENCES resources (tenant_id, id),
    ticket_id uuid,
    FOREIGN KEY (tenant_id, ticket_id) REFERENCES maintenance_tickets (tenant_id, id),
    slot tstzrange NOT NULL,
    reason text NOT NULL CHECK (btrim(reason) <> ''),
    CHECK (NOT isempty(slot) AND lower_inc(slot) AND isfinite(lower(slot))
               AND NOT upper_inc(slot) AND (upper_inf(slot) OR isfinite(upper(slot)))),
    UNIQUE (tenant_id, id)
);

CREATE INDEX resource_search ON resources (tenant_id, campus_id, type, id);
CREATE INDEX ticket_board ON maintenance_tickets (tenant_id, state, due_at, id);
CREATE INDEX closure_calendar ON resource_closures USING gist (tenant_id, resource_id, slot);

-- Writing the shared resource row serializes both tables. At stricter isolation
-- levels a stale writer must retry the transaction after a serialization error.
CREATE FUNCTION guard_calendar_write() RETURNS trigger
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
                  AND slot && NEW.slot) THEN
            RAISE EXCEPTION 'Resource closed for this interval'
                USING ERRCODE = '23P01', CONSTRAINT = 'closed_resource_interval';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER guard_allocation BEFORE INSERT OR UPDATE ON allocations
    FOR EACH ROW EXECUTE FUNCTION guard_calendar_write();
CREATE TRIGGER guard_closure BEFORE INSERT OR UPDATE ON resource_closures
    FOR EACH ROW EXECUTE FUNCTION guard_calendar_write();
