CREATE TABLE institutions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slug text NOT NULL UNIQUE CHECK (slug <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    status text NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED'))
);

CREATE TABLE users (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    issuer text NOT NULL,
    subject text NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    preferences jsonb NOT NULL DEFAULT '{}',
    UNIQUE (issuer, subject)
);

CREATE TABLE roles (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code text NOT NULL UNIQUE,
    label text NOT NULL,
    UNIQUE (id, code)
);

CREATE TABLE permissions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code text NOT NULL UNIQUE
);

CREATE TABLE role_permissions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    role_id uuid NOT NULL REFERENCES roles(id),
    permission_id uuid NOT NULL REFERENCES permissions(id),
    UNIQUE (role_id, permission_id)
);

CREATE TABLE platform_grants (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id),
    role_id uuid NOT NULL,
    role_code text GENERATED ALWAYS AS ('PLATFORM_ADMIN') STORED,
    valid_until timestamptz,
    FOREIGN KEY (role_id, role_code) REFERENCES roles(id, code),
    UNIQUE (user_id, role_id)
);

CREATE TABLE platform_audit_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    operator_id uuid NOT NULL REFERENCES users(id),
    institution_id uuid REFERENCES institutions(id),
    action text NOT NULL,
    reason text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    correlation_id text NOT NULL
);

CREATE TABLE campuses (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    name text NOT NULL CHECK (btrim(name) <> ''),
    iana_zone text NOT NULL,
    UNIQUE (tenant_id, name),
    UNIQUE (tenant_id, id)
);

CREATE TABLE departments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    campus_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, campus_id) REFERENCES campuses (tenant_id, id),
    name text NOT NULL CHECK (btrim(name) <> ''),
    UNIQUE (tenant_id, campus_id, id),
    UNIQUE (tenant_id, campus_id, name),
    UNIQUE (tenant_id, id)
);

CREATE TABLE clubs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    campus_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, campus_id) REFERENCES campuses (tenant_id, id),
    name text NOT NULL CHECK (btrim(name) <> ''),
    UNIQUE (tenant_id, campus_id, name),
    UNIQUE (tenant_id, id)
);

CREATE TABLE laboratories (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    department_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id),
    name text NOT NULL CHECK (btrim(name) <> ''),
    UNIQUE (tenant_id, department_id, id),
    UNIQUE (tenant_id, department_id, name),
    UNIQUE (tenant_id, id)
);

CREATE TABLE memberships (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    user_id uuid NOT NULL REFERENCES users(id),
    status text NOT NULL CHECK (status IN ('ACTIVE', 'INVITED', 'DISABLED')),
    display_name text NOT NULL,
    UNIQUE (tenant_id, user_id),
    UNIQUE (tenant_id, id)
);

CREATE TABLE role_grants (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL REFERENCES institutions(id),
    membership_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, membership_id) REFERENCES memberships (tenant_id, id),
    role_id uuid NOT NULL,
    role_code text NOT NULL CHECK (role_code <> 'PLATFORM_ADMIN'),
    FOREIGN KEY (role_id, role_code) REFERENCES roles(id, code),
    campus_id uuid,
    FOREIGN KEY (tenant_id, campus_id) REFERENCES campuses (tenant_id, id),
    department_id uuid,
    FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id),
    club_id uuid,
    FOREIGN KEY (tenant_id, club_id) REFERENCES clubs (tenant_id, id),
    laboratory_id uuid,
    FOREIGN KEY (tenant_id, laboratory_id) REFERENCES laboratories (tenant_id, id),
    valid_from timestamptz NOT NULL,
    valid_until timestamptz CHECK (valid_until > valid_from),
    CHECK (num_nonnulls(campus_id, department_id, club_id, laboratory_id) <= 1),
    CHECK (role_code <> 'CLUB_ORGANIZER' OR club_id IS NOT NULL),
    UNIQUE NULLS NOT DISTINCT (tenant_id, membership_id, role_id, campus_id, department_id, club_id, laboratory_id, valid_from, valid_until),
    UNIQUE (tenant_id, id)
);

INSERT INTO roles (code, label) VALUES
    ('PLATFORM_ADMIN', 'Platform Administrator'),
    ('INSTITUTION_ADMIN', 'Institution Administrator'),
    ('CAMPUS_ADMIN', 'Campus Administrator'),
    ('HOD', 'Head of Department'),
    ('FACULTY', 'Faculty'),
    ('STUDENT', 'Student'),
    ('CLUB_ORGANIZER', 'Club Organizer'),
    ('RESOURCE_MANAGER', 'Resource Manager'),
    ('FACILITIES_DISPATCHER', 'Facilities Dispatcher'),
    ('TECHNICIAN', 'Technician'),
    ('AUDITOR', 'Auditor');
