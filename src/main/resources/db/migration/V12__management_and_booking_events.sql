-- Preserve historical plans and the V9 hours constraint.
ALTER TABLE d_management_plan DROP CONSTRAINT d_management_plan_kind_check,
    DROP CONSTRAINT d_management_plan_check,
    ADD CONSTRAINT d_plan_kind CHECK (kind IN
        ('HOURS','CLOSE','RESTORE','RETIRE_ROOM','RETIRE_SEAT','SUSPEND_SEAT','RESTORE_SEAT')),
    ADD CONSTRAINT d_plan_scope CHECK (
        (kind IN ('RETIRE_SEAT','SUSPEND_SEAT','RESTORE_SEAT')) = (seat_id IS NOT NULL));

CREATE TABLE m1_repair_timeout (
    booking_id text PRIMARY KEY REFERENCES m1_no_show_violation(booking_id),
    repair_id text NOT NULL
);
CREATE INDEX m1_timeout_by_repair ON m1_repair_timeout(repair_id);

ALTER TABLE m1_booking ADD COLUMN reminded_before_at timestamptz,
    ADD COLUMN reminded_late_at timestamptz;
