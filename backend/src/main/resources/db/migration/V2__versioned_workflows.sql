CREATE TABLE workflow_definitions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    department_id uuid,
    FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id),
    name text NOT NULL CHECK (btrim(name) <> ''),
    draft_graph jsonb NOT NULL,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, id)
);

CREATE TABLE workflow_versions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    definition_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, definition_id) REFERENCES workflow_definitions (tenant_id, id),
    number bigint NOT NULL CHECK (number > 0),
    graph jsonb NOT NULL,
    published_at timestamptz NOT NULL DEFAULT now(),
    publisher_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, publisher_id) REFERENCES memberships (tenant_id, id),
    UNIQUE (tenant_id, definition_id, number),
    UNIQUE (tenant_id, id)
);

CREATE TABLE requests (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    requester_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, requester_id) REFERENCES memberships (tenant_id, id),
    workflow_version_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, workflow_version_id) REFERENCES workflow_versions (tenant_id, id),
    club_id uuid,
    FOREIGN KEY (tenant_id, club_id) REFERENCES clubs (tenant_id, id),
    state text NOT NULL CHECK (state IN ('DRAFT', 'SUBMITTED', 'IN_REVIEW', 'RETURNED', 'REJECTED', 'CANCELLED', 'EXPIRED', 'APPROVAL_COMPLETE', 'ALLOCATING', 'CONFIRMED', 'COMPLETED', 'ALLOCATION_CONFLICT')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, id)
);

CREATE TABLE request_revisions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    request_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, request_id) REFERENCES requests (tenant_id, id),
    number bigint NOT NULL CHECK (number > 0),
    snapshot jsonb NOT NULL,
    submitted_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, request_id, number),
    UNIQUE (tenant_id, request_id, id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE workflow_instances (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    request_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, request_id) REFERENCES requests (tenant_id, id),
    state text NOT NULL CHECK (state IN ('RUNNING', 'SUSPENDED', 'COMPLETED', 'CANCELLED', 'REJECTED', 'EXPIRED')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, request_id),
    UNIQUE (tenant_id, request_id, id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE node_executions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    request_id uuid NOT NULL,
    instance_id uuid NOT NULL,
    revision_id uuid NOT NULL,
    node_key text NOT NULL,
    attempt bigint NOT NULL CHECK (attempt > 0),
    state text NOT NULL CHECK (state IN ('READY', 'RUNNING', 'WAITING', 'COMPLETED', 'CANCELLED', 'FAILED')),
    evaluation jsonb,
    FOREIGN KEY (tenant_id, request_id, instance_id) REFERENCES workflow_instances(tenant_id, request_id, id),
    FOREIGN KEY (tenant_id, request_id, revision_id) REFERENCES request_revisions(tenant_id, request_id, id),
    UNIQUE (tenant_id, instance_id, node_key, revision_id, attempt),
    UNIQUE (tenant_id, id)
);

CREATE TABLE approval_tasks (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    execution_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, execution_id) REFERENCES node_executions (tenant_id, id),
    assignee_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, assignee_id) REFERENCES memberships (tenant_id, id),
    state text NOT NULL CHECK (state IN ('PENDING', 'DECIDED', 'CANCELLED', 'SUPERSEDED', 'EXPIRED')),
    due_at timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (tenant_id, execution_id, assignee_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE decisions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    task_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, task_id) REFERENCES approval_tasks (tenant_id, id),
    actor_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, actor_id) REFERENCES memberships (tenant_id, id),
    outcome text NOT NULL CHECK (outcome IN ('APPROVE', 'REJECT', 'RETURN')),
    reason text,
    decided_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, task_id),
    UNIQUE (tenant_id, id)
);

CREATE INDEX approval_inbox ON approval_tasks (tenant_id, assignee_id, state, due_at, id);
