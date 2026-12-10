package org.roomreservation.seatbooking.internal.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (source.type() == SourceType.M2_APPROVAL) {
            locks.roomExclusive(target.roomId());
            if (!command.start().isAfter(now)) {
                throw new IllegalStateException("The approved interval has already started");
            }
            if (roomRepairActive(target.roomId())) {
                throw new IllegalStateException("The room has an active repair restriction");
            }
        }
        var result = store.insert(storeSource(source), storeTarget(target), command.start(), command.end(), now);
        switch (result) {
            case SOURCE_CONFLICT -> throw new IllegalStateException("Restriction source already used with a different scope");
            case REPLAY -> {
                return new Effect(source, cancelledBy(source), true);
            }
            case INSERTED -> { /* continue */ }
        }
        List<String> cancelled = new ArrayList<>();
        for (var booking : affectedBookings(command, now)) {
            boolean overdue = !now.truncatedTo(ChronoUnit.SECONDS)
                    .isBefore(booking.start().plusSeconds(OVERDUE_AFTER_SECONDS));
            if (source.type() == SourceType.M3_REPAIR && !booking.start().isAfter(now) && overdue) {
                // BP-02 AC-30: the timeout is settled first, with its single violation.
                cancelForNoShow(booking, now);
            } else {
                cancelForSource(booking, source, command.businessOperationId(), now);
            }
            cancelled.add(booking.id());
        }
        return new Effect(source, cancelled, false);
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
                    SELECT booking_id, student_id, starts_at FROM m1_booking
                    WHERE status = 'ACTIVE' AND room_id = ? AND starts_at > ?
                      AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                    ORDER BY booking_id FOR UPDATE
                    """, (rs, i) -> new AffectedBooking(rs.getString(1), rs.getString(2),
                    rs.getTimestamp(3).toInstant()), target.roomId(), Timestamp.from(now),
                    Timestamp.from(command.start()), Timestamp.from(command.end()));
        }
        // BP-07 AC-21: future bookings and started bookings that are not checked in; checked-in use is kept.
        return jdbc.query("""
                SELECT booking_id, student_id, starts_at FROM m1_booking
                WHERE status = 'ACTIVE' AND checked_in_at IS NULL AND room_id = ?
                  AND (CAST(? AS text) IS NULL OR seat_id = ?) AND ends_at > ?
                ORDER BY booking_id FOR UPDATE
                """, (rs, i) -> new AffectedBooking(rs.getString(1), rs.getString(2),
                rs.getTimestamp(3).toInstant()), target.roomId(), target.seatId(), target.seatId(),
                Timestamp.from(now));
    }

    private void cancelForSource(AffectedBooking booking, Source source, String operationId, Instant now) {
        String reason = source.type() == SourceType.M2_APPROVAL ? "ROOM_APPROVAL" : "REPAIR";
        int updated = jdbc.update("""
                UPDATE m1_booking SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?,
                    cancel_source_type = ?, cancel_source_id = ?
                WHERE booking_id = ? AND status = 'ACTIVE'
                """, Timestamp.from(now), reason, source.type().name(), source.id(), booking.id());
        if (updated != 1) throw new IllegalStateException("Locked booking could not be cancelled");
        String content = source.type() == SourceType.M2_APPROVAL
                ? "你的座位预约因整间教室获批使用已取消，不记违约。"
                : "你的座位预约因教室或座位报修已取消，不记违约。";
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
                ORDER BY booking_id
                """, String.class, source.type().name(), source.id());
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

    private record AffectedBooking(String id, String studentId, Instant start) {}
}
