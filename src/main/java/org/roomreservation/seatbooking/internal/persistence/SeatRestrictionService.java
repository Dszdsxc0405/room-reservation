package org.roomreservation.seatbooking.internal.persistence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class SeatRestrictionService implements SeatRestrictionPort {
    private final JdbcTemplate jdbc;
    private final BookingCoordinationLocks locks;
    private final JdbcSeatRestrictionStore store;
    private final InAppNoticePort notices;
    private final Clock clock;
    private final Consumer<String> processNoShow;

    public SeatRestrictionService(JdbcTemplate jdbc, BookingCoordinationLocks locks,
                                  InAppNoticePort notices, Clock clock, Consumer<String> processNoShow) {
        this.jdbc = jdbc;
        this.locks = locks;
        this.store = new JdbcSeatRestrictionStore(jdbc, locks);
        this.notices = notices;
        this.clock = clock;
        this.processNoShow = processNoShow;
    }

    @Override
    public void lockRepairResource(String room, String seat) {
        requireTransaction();
        if (seat == null) {
            locks.roomExclusive(room);
        } else {
            locks.roomShared(room);
            locks.seatExclusive(room, seat);
        }
    }

    @Override
    public void apply(Change change) {
        requireTransaction();
        var stored = store.insert(source(change), target(change), change.start(), change.end(), change.decisionAt());
        if (stored == JdbcSeatRestrictionStore.InsertResult.REPLAY) return;
        if (stored == JdbcSeatRestrictionStore.InsertResult.SOURCE_CONFLICT) {
            throw new IllegalStateException("限制来源与原记录不一致");
        }

        boolean repair = change.source() == Source.M3_REPAIR;
        Instant start = repair ? change.decisionAt() : change.start();
        var bookings = jdbc.query("""
                SELECT booking_id, student_id, starts_at FROM m1_booking
                WHERE status = 'ACTIVE' AND room_id = ?
                  AND (CAST(? AS text) IS NULL OR seat_id = ?)
                  AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                  AND (starts_at > ? OR (? AND checked_in_at IS NULL))
                ORDER BY booking_id FOR UPDATE
                """, (rs, row) -> new AffectedBooking(rs.getString(1), rs.getString(2),
                rs.getTimestamp(3).toInstant()), change.roomId(), change.seatId(), change.seatId(),
                start.atOffset(ZoneOffset.UTC), change.end() == null ? null : change.end().atOffset(ZoneOffset.UTC),
                change.decisionAt().atOffset(ZoneOffset.UTC), repair);
        for (var booking : bookings) {
            Instant at = clock.instant();
            if (repair && !at.isBefore(booking.start().plusSeconds(901))) {
                processNoShow.accept(booking.id());
            } else {
                cancel(change, booking, at);
            }
        }
    }

    private void cancel(Change change, AffectedBooking booking, Instant at) {
        String reason = change.source().name();
        jdbc.update("""
                UPDATE m1_booking SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?,
                       cancel_source_type = ?, cancel_source_id = ? WHERE booking_id = ?
                """, Timestamp.from(at), reason, reason, change.sourceId(), booking.id());
        notices.enqueue(new NoticeEvent(change.sourceId(), "cancel-seat-booking", "BOOKING_CANCELLED",
                "BOOKING", booking.id(), booking.student(), "你的座位预约因整室安排或报修取消。", at));
    }

    @Override
    public void release(Change change) {
        requireTransaction();
        if (store.release(source(change), target(change), change.decisionAt()).isEmpty()) {
            throw new IllegalStateException("找不到这个限制来源");
        }
    }

    @Override
    public Optional<Instant> protectedUseEnd(String room, String seat, Instant at) {
        requireTransaction();
        Timestamp end = jdbc.queryForObject("""
                SELECT max(ends_at) FROM m1_booking
                WHERE room_id = ? AND (CAST(? AS text) IS NULL OR seat_id = ?)
                  AND status = 'ACTIVE' AND checked_in_at IS NOT NULL
                  AND starts_at <= ? AND ends_at > ?
                """, Timestamp.class, room, seat, seat, Timestamp.from(at), Timestamp.from(at));
        return Optional.ofNullable(end).map(Timestamp::toInstant);
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("M1 restriction requires an active business transaction");
        }
    }

    private static JdbcSeatRestrictionStore.Source source(Change change) {
        return new JdbcSeatRestrictionStore.Source(
                JdbcSeatRestrictionStore.SourceType.valueOf(Objects.requireNonNull(change.source()).name()),
                change.sourceId());
    }

    private static JdbcSeatRestrictionStore.Target target(Change change) {
        return new JdbcSeatRestrictionStore.Target(change.roomId(), change.seatId());
    }

    private record AffectedBooking(String id, String student, Instant start) {}
}
