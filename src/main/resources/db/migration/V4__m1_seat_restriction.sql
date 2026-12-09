CREATE TABLE m1_seat_restriction (
    source_type text NOT NULL,
    source_id text NOT NULL,
    room_id text NOT NULL,
    seat_id text,
    effective_start timestamptz NOT NULL,
    effective_end timestamptz,
    applied_at timestamptz NOT NULL,
    immediate boolean NOT NULL,
    released_at timestamptz,
    PRIMARY KEY (source_type, source_id),
    CONSTRAINT m1_restriction_source_valid
        CHECK (source_type IN ('M2_APPROVAL', 'M3_REPAIR', 'D_SEAT_RETIREMENT')),
    CONSTRAINT m1_restriction_scope_valid CHECK (
        (source_type = 'M2_APPROVAL' AND seat_id IS NULL AND effective_end IS NOT NULL AND NOT immediate)
        OR (source_type = 'M3_REPAIR' AND effective_end IS NULL AND immediate)
        -- A retirement can be immediate or scheduled. Both restrict from effective_start.
        OR (source_type = 'D_SEAT_RETIREMENT' AND seat_id IS NOT NULL AND effective_end IS NULL)
    ),
    CONSTRAINT m1_restriction_range_valid CHECK (effective_end IS NULL OR effective_start < effective_end),
    CONSTRAINT m1_restriction_immediate_start CHECK (NOT immediate OR effective_start = applied_at)
);

-- A recurring or partial D_ROOM_PLAN is evaluated through D's opening policy;
-- it cannot be represented as a continuous room block here.
CREATE INDEX m1_seat_restriction_active_idx
    ON m1_seat_restriction USING gist (room_id, tstzrange(effective_start, effective_end, '[)'))
    WHERE released_at IS NULL;
