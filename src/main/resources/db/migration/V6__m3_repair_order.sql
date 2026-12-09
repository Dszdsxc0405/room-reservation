CREATE TABLE m3_repair_order (
    id uuid PRIMARY KEY,
    room_id text NOT NULL,
    seat_id text,
    reporter_id text NOT NULL,
    description text NOT NULL,
    reported_at timestamptz NOT NULL,
    state text NOT NULL CHECK (state IN ('REPORTED', 'ASSIGNED', 'REPAIRING', 'AWAITING_ACCEPTANCE',
                                        'REWORK_REQUIRED', 'ACCEPTED', 'CANCELLED')),
    administrator_id text,
    technician_id text,
    assigned_at timestamptz,
    started_at timestamptz,
    round integer NOT NULL DEFAULT 0 CHECK (round >= 0),
    escalated boolean NOT NULL DEFAULT false,
    CHECK ((round = 0 AND started_at IS NULL) OR (round > 0 AND started_at IS NOT NULL)),
    CHECK ((administrator_id IS NULL AND technician_id IS NULL AND assigned_at IS NULL)
        OR (administrator_id IS NOT NULL AND technician_id IS NOT NULL AND assigned_at IS NOT NULL))
);

CREATE UNIQUE INDEX m3_one_active_room_order
    ON m3_repair_order (room_id)
    WHERE seat_id IS NULL AND state NOT IN ('ACCEPTED', 'CANCELLED');
CREATE UNIQUE INDEX m3_one_active_seat_order
    ON m3_repair_order (room_id, seat_id)
    WHERE seat_id IS NOT NULL AND state NOT IN ('ACCEPTED', 'CANCELLED');
CREATE INDEX m3_repair_escalation_due ON m3_repair_order (started_at, id)
    WHERE state = 'REPAIRING' AND NOT escalated;

CREATE TABLE m3_repair_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id uuid NOT NULL REFERENCES m3_repair_order (id),
    action text NOT NULL,
    actor_id text NOT NULL,
    detail text NOT NULL,
    occurred_at timestamptz NOT NULL
);
CREATE INDEX m3_repair_history_order ON m3_repair_history (order_id, id);
