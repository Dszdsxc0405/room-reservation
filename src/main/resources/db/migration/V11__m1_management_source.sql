-- The D plan is immutable. M1 records its application and release for replay and traceability.
-- Current eligibility comes from D, including recurring hours and subsequent restorations.
CREATE TABLE m1_management_source (
    plan_id text PRIMARY KEY,
    room_id text NOT NULL,
    seat_id text,
    effective_at timestamptz NOT NULL,
    actor_id text NOT NULL,
    released_at timestamptz
);
