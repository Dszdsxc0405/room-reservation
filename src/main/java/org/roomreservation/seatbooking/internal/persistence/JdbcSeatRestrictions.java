package org.roomreservation.seatbooking.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** M1 implementation of the restriction port. All writes stay inside M1's tables. */
public final class JdbcSeatRestrictions implements SeatRestrictionPort {
    /** BP-02: the check-in window closes 15 minutes after the start; the next second is overdue. */
    private static final long OVERDUE_AFTER_SECONDS = 15 * 60 + 1;

    private final JdbcTemplate jdbc;
    private final BookingCoordinationLocks locks;
    private final JdbcSeatRestrictionStore store;
    private final InAppNoticePort notices;
    private final NoShowNoticeWriter noShowNotices;
    private final InstantSource clock;

    public JdbcSeatRestrictions(JdbcTemplate jdbc, BookingCoordinationLocks locks, InAppNoticePort notices,
                                NoShowNoticeWriter noShowNotices, InstantSource clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.locks = Objects.requireNonNull(locks);
        this.store = new JdbcSeatRestrictionStore(jdbc, locks);
        this.notices = Objects.requireNonNull(notices);
        this.noShowNotices = Objects.requireNonNull(noShowNotices);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Effect apply(Apply command) {
        requireTransaction();
        var source = command.source();
        var target = command.target();
        if (source.type() == SourceType.M2_APPROVAL) locks.roomExclusive(target.roomId());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var result = store.insert(storeSource(source), storeTarget(target), command.start(), command.end(), now);
        switch (result) {
            case SOURCE_CONFLICT -> throw new IllegalStateException("Restriction source already used with a different scope");
            case REPLAY -> {
                return new Effect(source, cancelledBy(source), true);
            }
            case INSERTED -> { /* continue */ }
        }
        // Check mutable approval conditions only for a new source, never for a replay.
        if (source.type() == SourceType.M2_APPROVAL) {
            if (!command.start().isAfter(now)) {
                throw new IllegalStateException("The approved interval has already started");
            }
            if (roomRepairActive(target.roomId())) {
                throw new IllegalStateException("The room has an active repair restriction");
            }
        }
        List<String> cancelled = new ArrayList<>();
        var locked = affectedBookings(command, now);
        // A repair may have waited on a check-in. Use the time after FOR UPDATE returns.
        if (source.type() == SourceType.M3_REPAIR) now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        for (var booking : locked) {
            boolean overdue = !now.truncatedTo(ChronoUnit.SECONDS)
                    .isBefore(booking.start().plusSeconds(OVERDUE_AFTER_SECONDS));
            if (source.type() == SourceType.M3_REPAIR && !booking.start().isAfter(now) && overdue) {
                // BP-02 AC-30: the timeout is settled first, with its single violation.
                cancelForNoShow(booking, now);
                // Keep the violation independent of the repair cancellation reason.
                jdbc.update("INSERT INTO m1_repair_timeout (repair_id, booking_id) VALUES (?, ?)",
                        source.id(), booking.id());
            } else {
                cancelForSource(booking, source, command.businessOperationId(), now);
            }
            cancelled.add(booking.id());
        }
        return new Effect(source, cancelled, false);
    }

    @Override
    public void applyManagementChange(String operationId, String roomId, String seatId, Instant effectiveAt,
                                      Instant now, String actorId, boolean temporarySeat, boolean roomClosure,
                                      BiPredicate<Instant, Instant> conflicts) {
        requireTransaction();
        int inserted = jdbc.update("""
                INSERT INTO m1_management_source (plan_id, room_id, seat_id, effective_at, actor_id)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (plan_id) DO NOTHING
                """, operationId, roomId, seatId, Timestamp.from(effectiveAt), actorId);
        if (inserted == 0) {
            boolean samePlan = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT room_id = ? AND seat_id IS NOT DISTINCT FROM CAST(? AS text)
                           AND effective_at = ? AND actor_id = ?
                    FROM m1_management_source WHERE plan_id = ?
                    """, Boolean.class, roomId, seatId, Timestamp.from(effectiveAt), actorId, operationId));
            if (!samePlan) throw new IllegalStateException("Management plan ID reused with different facts");
            return;
        }
        // A plan changes future availability only. Already started bookings keep their check-in
        // window and continue through the ordinary timeout process.
        var candidates = jdbc.query("""
                SELECT booking_id, student_id, starts_at, ends_at FROM m1_booking
                WHERE room_id = ? AND status = 'ACTIVE' AND starts_at > ? AND ends_at > ?
                  AND (CAST(? AS text) IS NULL OR seat_id = ?)
                ORDER BY booking_id FOR UPDATE
                """, JdbcSeatRestrictions::affectedBooking,
                roomId, Timestamp.from(now), Timestamp.from(effectiveAt), seatId, seatId);
        for (var booking : candidates) {
            if (!conflicts.test(booking.start(), booking.end())) continue;
            if (roomClosure) {
                cancel(booking, "ROOM_CLOSURE", "D_ROOM_PLAN", operationId, operationId,
                        "你的座位预约因教室停用已取消，不记违约。", now);
                continue;
            }
            if (temporarySeat) {
                cancel(booking, "SEAT_SUSPENSION", "D_SEAT_PLAN", operationId, operationId,
                        "你的座位预约因座位停用已取消，不记违约。", now);
                continue;
            }
            cancel(booking, seatId == null ? "OPENING_CHANGE" : "SEAT_RETIREMENT",
                    seatId == null ? "D_ROOM_PLAN" : "D_SEAT_RETIREMENT", operationId, operationId,
                    seatId == null ? "你的座位预约因教室开放安排变更已取消，不记违约。"
                            : "你的座位预约因座位注销已取消，不记违约。", now);
        }
    }

    @Override
    public void releaseManagementChange(String operationId, String roomId, String seatId, Instant now) {
        requireTransaction();
        int matched = jdbc.update("""
                UPDATE m1_management_source SET released_at = COALESCE(released_at, ?)
                WHERE plan_id = ? AND room_id = ? AND seat_id IS NOT DISTINCT FROM CAST(? AS text)
                """, Timestamp.from(now), operationId, roomId, seatId);
        if (matched != 1) throw new IllegalStateException("Management plan source not found");
    }

    @Override
    public void release(Source source, Target target, String actorId) {
        requireTransaction();
        if (store.release(storeSource(source), storeTarget(target), clock.instant()).isEmpty()) {
            throw new IllegalStateException("SOURCE_NOT_ACTIVE: " + source);
        }
    }

    @Override
    public Optional<Instant> protectedUseEnd(Target target, Instant at) {
        Timestamp end = jdbc.queryForObject("""
                SELECT max(ends_at) FROM m1_booking
                WHERE status = 'ACTIVE' AND checked_in_at IS NOT NULL AND room_id = ?
                  AND (CAST(? AS text) IS NULL OR seat_id = ?)
                  AND starts_at <= ? AND ends_at > ?
                """, Timestamp.class, target.roomId(), target.seatId(), target.seatId(),
                Timestamp.from(at), Timestamp.from(at));
        return Optional.ofNullable(end).map(Timestamp::toInstant);
    }

    @Override
    public void lock(Target target) {
        if (target.seatId() == null) {
            locks.roomExclusive(target.roomId());
        } else {
            locks.roomShared(target.roomId());
            locks.seatExclusive(target.roomId(), target.seatId());
        }
    }

    private boolean roomRepairActive(String roomId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM m1_seat_restriction
                  WHERE room_id = ? AND seat_id IS NULL AND source_type = 'M3_REPAIR' AND released_at IS NULL)
                """, Boolean.class, roomId));
    }

    private List<AffectedBooking> affectedBookings(Apply command, Instant now) {
        var target = command.target();
        if (command.source().type() == SourceType.M2_APPROVAL) {
            // BP-06 AC-18/29: only future bookings that overlap the approved interval.
            return jdbc.query("""
                    SELECT booking_id, student_id, starts_at, ends_at FROM m1_booking
                    WHERE status = 'ACTIVE' AND room_id = ? AND starts_at > ?
                      AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                    ORDER BY booking_id FOR UPDATE
                    """, JdbcSeatRestrictions::affectedBooking, target.roomId(), Timestamp.from(now),
                    Timestamp.from(command.start()), Timestamp.from(command.end()));
        }
        // BP-07 AC-21: future bookings and started bookings that are not checked in; checked-in use is kept.
        return jdbc.query("""
                SELECT booking_id, student_id, starts_at, ends_at FROM m1_booking
                WHERE status = 'ACTIVE' AND checked_in_at IS NULL AND room_id = ?
                  AND (CAST(? AS text) IS NULL OR seat_id = ?) AND ends_at > ?
                ORDER BY booking_id FOR UPDATE
                """, JdbcSeatRestrictions::affectedBooking, target.roomId(), target.seatId(), target.seatId(),
                Timestamp.from(now));
    }

    private void cancelForSource(AffectedBooking booking, Source source, String operationId, Instant now) {
        String reason = source.type() == SourceType.M2_APPROVAL ? "ROOM_APPROVAL" : "REPAIR";
        String content = source.type() == SourceType.M2_APPROVAL
                ? "你的座位预约因整间教室获批使用已取消，不记违约。"
                : "你的座位预约因教室或座位报修已取消，不记违约。";
        cancel(booking, reason, source.type().name(), source.id(), operationId, content, now);
    }

    private void cancel(AffectedBooking booking, String reason, String sourceType, String sourceId,
                        String operationId, String content, Instant now) {
        int updated = jdbc.update("""
                UPDATE m1_booking SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?,
                    cancel_source_type = ?, cancel_source_id = ?
                WHERE booking_id = ? AND status = 'ACTIVE'
                """, Timestamp.from(now), reason, sourceType, sourceId, booking.id());
        if (updated != 1) throw new IllegalStateException("Locked booking could not be cancelled");
        notices.enqueue(new NoticeEvent(operationId, "m1-cancel-" + booking.id(), "BOOKING_CANCELLED",
                "SEAT_BOOKING", booking.id(), booking.studentId(), content, now));
    }

    private void cancelForNoShow(AffectedBooking booking, Instant now) {
        int updated = jdbc.update("""
                UPDATE m1_booking SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = 'NO_SHOW'
                WHERE booking_id = ? AND status = 'ACTIVE' AND checked_in_at IS NULL
                """, Timestamp.from(now), booking.id());
        if (updated != 1) throw new IllegalStateException("Locked booking could not be cancelled for no-show");
        jdbc.update("INSERT INTO m1_no_show_violation (booking_id, occurred_at) VALUES (?, ?)",
                booking.id(), Timestamp.from(now));
        noShowNotices.enqueueNoShow(booking.id(), booking.studentId(), now);
    }

    private List<String> cancelledBy(Source source) {
        return jdbc.queryForList("""
                SELECT booking_id FROM m1_booking WHERE cancel_source_type = ? AND cancel_source_id = ?
                UNION ALL SELECT booking_id FROM m1_repair_timeout WHERE ? = 'M3_REPAIR' AND repair_id = ?
                ORDER BY booking_id
                """, String.class, source.type().name(), source.id(), source.type().name(), source.id());
    }

    private static JdbcSeatRestrictionStore.Source storeSource(Source source) {
        return new JdbcSeatRestrictionStore.Source(
                JdbcSeatRestrictionStore.SourceType.valueOf(source.type().name()), source.id());
    }

    private static JdbcSeatRestrictionStore.Target storeTarget(Target target) {
        return new JdbcSeatRestrictionStore.Target(target.roomId(), target.seatId());
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Restriction changes must join the caller's transaction");
        }
    }

    private static AffectedBooking affectedBooking(ResultSet row, int index) throws SQLException {
        return new AffectedBooking(row.getString("booking_id"), row.getString("student_id"),
                row.getTimestamp("starts_at").toInstant(), row.getTimestamp("ends_at").toInstant());
    }

    private record AffectedBooking(String id, String studentId, Instant start, Instant end) {}
}
