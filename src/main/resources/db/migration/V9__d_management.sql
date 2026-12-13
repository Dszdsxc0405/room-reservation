CREATE TABLE d_management_operation (
    operation_id text PRIMARY KEY,
    actor_id text NOT NULL,
    payload text NOT NULL,
    created_at timestamptz NOT NULL
);

-- Keep each change immutable. Withdrawal only marks its own source.
CREATE TABLE d_management_plan (
    id text PRIMARY KEY REFERENCES d_management_operation(operation_id),
    sequence_no bigint GENERATED ALWAYS AS IDENTITY,
    room_id text NOT NULL,
    seat_id text,
    kind text NOT NULL CHECK (kind IN ('HOURS','CLOSE','RESTORE','RETIRE_SEAT')),
    effective_at timestamptz NOT NULL,
    opens_at time,
    closes_at time,
    cancelled_at timestamptz,
    CHECK ((kind = 'RETIRE_SEAT') = (seat_id IS NOT NULL)),
    CHECK (CASE WHEN kind = 'HOURS' THEN opens_at IS NOT NULL AND closes_at IS NOT NULL
                AND opens_at < closes_at ELSE opens_at IS NULL AND closes_at IS NULL END)
);

CREATE INDEX d_active_changes ON d_management_plan(room_id, effective_at, sequence_no)
    WHERE cancelled_at IS NULL;
