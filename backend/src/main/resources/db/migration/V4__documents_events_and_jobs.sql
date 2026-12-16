CREATE TABLE scheduled_jobs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    dedup_key text NOT NULL,
    type text NOT NULL,
    payload jsonb NOT NULL,
    run_at timestamptz NOT NULL,
    state text NOT NULL CHECK (state IN ('PENDING', 'RUNNING', 'COMPLETED', 'DEAD', 'CANCELLED')),
    lease_until timestamptz,
    fence bigint NOT NULL DEFAULT 0 CHECK (fence >= 0),
    attempts bigint NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    UNIQUE (tenant_id, dedup_key),
    UNIQUE (tenant_id, id)
);

CREATE TABLE report_runs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    requester_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, requester_id) REFERENCES memberships (tenant_id, id),
    filters jsonb NOT NULL,
    watermark text,
    state text NOT NULL CHECK (state IN ('PENDING', 'RUNNING', 'READY', 'FAILED', 'EXPIRED')),
    job_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, job_id) REFERENCES scheduled_jobs (tenant_id, id),
    UNIQUE (tenant_id, job_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE documents (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    owner_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, owner_id) REFERENCES memberships (tenant_id, id),
    request_id uuid,
    FOREIGN KEY (tenant_id, request_id) REFERENCES requests (tenant_id, id),
    ticket_id uuid,
    FOREIGN KEY (tenant_id, ticket_id) REFERENCES maintenance_tickets (tenant_id, id),
    report_id uuid,
    FOREIGN KEY (tenant_id, report_id) REFERENCES report_runs (tenant_id, id),
    object_key text NOT NULL CHECK (object_key LIKE tenant_id::text || '/%'),
    object_version text,
    digest text,
    bytes bigint CHECK (bytes >= 0),
    mime text,
    state text NOT NULL CHECK (state IN ('PENDING', 'QUARANTINED', 'READY', 'REJECTED', 'EXPIRED')),
    retain_until timestamptz,
    CHECK (num_nonnulls(request_id, ticket_id, report_id) = 1),
    CHECK (state <> 'READY' OR num_nonnulls(object_version, digest, bytes, mime) = 4),
    UNIQUE (tenant_id, object_key),
    UNIQUE (tenant_id, id)
);

CREATE TABLE upload_intents (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    document_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, document_id) REFERENCES documents (tenant_id, id),
    expected_bytes bigint NOT NULL CHECK (expected_bytes > 0),
    expected_digest text NOT NULL,
    expected_type text NOT NULL,
    expires_at timestamptz NOT NULL,
    state text NOT NULL CHECK (state IN ('PENDING', 'FINALIZED', 'REJECTED', 'EXPIRED')),
    UNIQUE (tenant_id, id)
);

CREATE TABLE notifications (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    recipient_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, recipient_id) REFERENCES memberships (tenant_id, id),
    event_id uuid NOT NULL,
    sequence bigint NOT NULL CHECK (sequence > 0),
    read_at timestamptz,
    summary text NOT NULL,
    UNIQUE (tenant_id, recipient_id, sequence),
    UNIQUE (tenant_id, recipient_id, event_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE deliveries (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    notification_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, notification_id) REFERENCES notifications (tenant_id, id),
    channel text NOT NULL CHECK (channel IN ('EMAIL', 'IN_APP')),
    attempts bigint NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_at timestamptz,
    state text NOT NULL CHECK (state IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'DEAD')),
    provider_ref text,
    UNIQUE (tenant_id, notification_id, channel),
    UNIQUE (tenant_id, id)
);

CREATE TABLE audit_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    actor_id uuid,
    FOREIGN KEY (tenant_id, actor_id) REFERENCES memberships (tenant_id, id),
    service_identity text,
    CHECK (num_nonnulls(actor_id, service_identity) = 1),
    action text NOT NULL,
    target_kind text NOT NULL,
    target_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    trace_id text NOT NULL,
    changes jsonb NOT NULL,
    UNIQUE (tenant_id, id)
);

CREATE TABLE outbox_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    event_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    schema_version bigint NOT NULL CHECK (schema_version > 0),
    payload jsonb NOT NULL,
    state text NOT NULL CHECK (state IN ('PENDING', 'SENDING', 'SENT', 'DEAD')),
    attempts bigint NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_at timestamptz NOT NULL DEFAULT now(),
    lease_until timestamptz,
    fence bigint NOT NULL DEFAULT 0 CHECK (fence >= 0),
    trace_id text NOT NULL,
    UNIQUE (tenant_id, id)
);

CREATE TABLE processed_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    consumer text NOT NULL,
    event_id uuid NOT NULL,
    committed_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, consumer, event_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE idempotency_records (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    actor_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, actor_id) REFERENCES memberships (tenant_id, id),
    operation text NOT NULL,
    client_key text NOT NULL,
    fingerprint text NOT NULL,
    http_status integer CHECK (http_status BETWEEN 100 AND 599),
    result jsonb,
    expires_at timestamptz NOT NULL,
    UNIQUE (tenant_id, actor_id, operation, client_key),
    UNIQUE (tenant_id, id)
);

CREATE INDEX audit_timeline ON audit_events (tenant_id, occurred_at DESC, id);
CREATE INDEX outbox_ready ON outbox_events (tenant_id, next_at, id) WHERE state = 'PENDING';
CREATE INDEX jobs_ready ON scheduled_jobs (tenant_id, run_at, id) WHERE state = 'PENDING';
