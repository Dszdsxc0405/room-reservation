package org.roomreservation.seatbooking.internal.persistence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.seatbooking.BookingReminders;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/** Each reminder and its outbox record commit together, independently of timeout processing. */
public class JdbcBookingReminders implements BookingReminders {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final InAppNoticePort notices;
    private final Clock clock;

    public JdbcBookingReminders(JdbcTemplate jdbc, TransactionTemplate tx, InAppNoticePort notices,
                                ObjectProvider<Clock> clocks) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.notices = notices;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(fixedDelayString = "${room-reservation.m1.reminder-delay-ms:5000}")
    public void poll() {
        Instant now = clock.instant();
        advance(now, now);
    }

    @Override
    public void advance(Instant previous, Instant now) {
        for (boolean late : new boolean[]{false, true}) {
            try {
                while (Boolean.TRUE.equals(tx.execute(status -> batch(previous, now, late) == 100))) {
                    // Commit between batches so sign-in and timeout processing can acquire the rows.
                }
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(getClass()).warn("M1 reminder batch failed", failure);
            }
        }
    }

    private int batch(Instant previous, Instant now, boolean late) {
        String column = late ? "reminded_late_at" : "reminded_before_at";
        long offset = late ? 600 : -900;
        var due = jdbc.query("""
                SELECT booking_id, student_id, starts_at FROM m1_booking
                WHERE status='ACTIVE' AND checked_in_at IS NULL AND %s IS NULL
                  AND starts_at > ? AND starts_at <= ?
                  AND created_at <= starts_at + ? * interval '1 second'
                ORDER BY starts_at, booking_id LIMIT 100 FOR UPDATE SKIP LOCKED
                """.formatted(column), (rs, i) -> new Due(rs.getString(1), rs.getString(2),
                rs.getTimestamp(3).toInstant().plusSeconds(offset)),
                Timestamp.from(previous.minusSeconds(late ? 901 : 0)), Timestamp.from(now.minusSeconds(offset)), offset);
        for (Due row : due) {
            String type = late ? "CHECK_IN_REMINDER" : "BOOKING_REMINDER";
            String text = late ? "预约开始已满 10 分钟，尚未签到。请在开始后 15 分钟内完成签到。"
                    : "你的座位预约将在 15 分钟后开始，请按时到达教室并签到。";
            notices.enqueue(new NoticeEvent(row.id(), type, type, "SEAT_BOOKING", row.id(),
                    row.student(), text, row.at()));
            jdbc.update("UPDATE m1_booking SET " + column + "=? WHERE booking_id=?", Timestamp.from(now), row.id());
        }
        return due.size();
    }

    private record Due(String id, String student, Instant at) {}
}
