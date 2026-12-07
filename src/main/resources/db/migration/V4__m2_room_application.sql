CREATE TABLE m2_application (
    id uuid PRIMARY KEY,
    applicant text NOT NULL,
    room_id text NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    purpose text NOT NULL CHECK (length(trim(purpose)) > 0),
    created_at timestamptz NOT NULL,
    state text NOT NULL CHECK (state IN (
        'ROOM_REVIEW', 'SYSTEM_REVIEW', 'APPROVED', 'REJECTED',
        'WITHDRAWN', 'EXPIRED', 'REVOKED', 'CANCELLED'
    )),
    deadline timestamptz,
    reason text,
    CHECK (starts_at < ends_at),
    CHECK ((state IN ('ROOM_REVIEW', 'SYSTEM_REVIEW')) = (deadline IS NOT NULL)),
    CHECK (deadline <= starts_at),
    EXCLUDE USING gist (
        room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (state = 'APPROVED')
);

CREATE INDEX m2_application_due ON m2_application (deadline, id) WHERE deadline IS NOT NULL;
CREATE INDEX m2_application_room_start ON m2_application (room_id, starts_at);

CREATE TABLE m2_invalidation (
    operation_id uuid PRIMARY KEY,
    room_id text NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    reason text NOT NULL,
    actor text NOT NULL
);

CREATE TABLE m2_application_event (
    application_id uuid NOT NULL REFERENCES m2_application(id),
    previous_state text NOT NULL,
    next_state text NOT NULL,
    actor text NOT NULL,
    reason text NOT NULL,
    occurred_at timestamptz NOT NULL,
    invalidation_id uuid REFERENCES m2_invalidation(operation_id),
    PRIMARY KEY (application_id, previous_state)
);

CREATE INDEX m2_event_invalidation ON m2_application_event (invalidation_id);
