-- D-owned master data, school policy, accounts, room authorizations and audit (BP-03/BP-05).
-- Demo rows live in db/seed and are loaded only where the seed location is enabled.

CREATE TABLE d_school_policy (
    id smallint PRIMARY KEY CHECK (id = 1),
    school_zone text NOT NULL,
    personal_max_hours integer NOT NULL CHECK (personal_max_hours > 0),
    room_max_hours integer NOT NULL CHECK (room_max_hours > 0),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0)
);

-- Baseline initial limits: 4 hours personal, 8 hours whole room (BP-05 AC-15).
INSERT INTO d_school_policy (id, school_zone, personal_max_hours, room_max_hours)
VALUES (1, 'Asia/Shanghai', 4, 8);

CREATE TABLE d_user (
    user_id text PRIMARY KEY,
    display_name text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('STUDENT', 'STAFF')),
    department text,
    password_hash text NOT NULL,
    active boolean NOT NULL DEFAULT true
);

CREATE TABLE d_user_role (
    user_id text NOT NULL REFERENCES d_user (user_id),
    role text NOT NULL CHECK (role IN ('SYSTEM_ADMIN', 'ROOM_ADMIN', 'TECHNICIAN')),
    PRIMARY KEY (user_id, role)
);

CREATE TABLE d_room (
    room_id text PRIMARY KEY,
    code text NOT NULL UNIQUE,
    name text NOT NULL,
    -- NULL means a campus-wide room.
    department text,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    opens_at time NOT NULL,
    closes_at time NOT NULL,
    CONSTRAINT d_room_opening_valid CHECK (opens_at < closes_at)
);

CREATE TABLE d_seat (
    room_id text NOT NULL REFERENCES d_room (room_id),
    seat_id text NOT NULL,
    code text NOT NULL UNIQUE,
    power_outlet boolean NOT NULL DEFAULT false,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    PRIMARY KEY (room_id, seat_id)
);

CREATE TABLE d_room_grant (
    user_id text NOT NULL REFERENCES d_user (user_id),
    room_id text NOT NULL REFERENCES d_room (room_id),
    role text NOT NULL CHECK (role IN ('ROOM_ADMIN', 'TECHNICIAN')),
    PRIMARY KEY (user_id, room_id, role)
);

CREATE TABLE d_audit_log (
    audit_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    module text NOT NULL,
    subject_type text NOT NULL,
    subject_id text NOT NULL,
    action text NOT NULL,
    actor_id text NOT NULL,
    occurred_at timestamptz NOT NULL,
    CONSTRAINT uq_d_audit_event UNIQUE (module, subject_type, subject_id, action, actor_id, occurred_at)
);

CREATE INDEX ix_d_audit_subject ON d_audit_log (subject_type, subject_id, occurred_at);
