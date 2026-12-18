package org.roomreservation.seatbooking.internal.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.roomreservation.platform.DailyRoomCodeFacts;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.seatbooking.SeatBookingPort;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.internal.persistence.BookingCoordinationLocks;
import org.roomreservation.seatbooking.internal.persistence.JdbcBookingLifecycleStore;
import org.roomreservation.seatbooking.internal.persistence.JdbcBookingReminders;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictions;
import org.roomreservation.seatbooking.internal.persistence.NoShowNoticeWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@Import(JdbcBookingReminders.class)
@Profile("web-demo")
class WebSeatBookingConfiguration {
    @Bean
    NoShowNoticeWriter webNoShowNotices(InAppNoticePort notices) {
        return (booking, student, at) -> notices.enqueue(new NoticeEvent(booking, "no-show", "BOOKING_NO_SHOW",
                "BOOKING", booking, student, "你的预约因未签到取消，已记录一次违约。", at));
    }

    @Bean
    BookingLifecycle webBookingLifecycle(JdbcTemplate jdbc, PlatformTransactionManager tx,
            BookingCoordinationLocks locks, DailyRoomCodeFacts codes, NoShowNoticeWriter notices, Clock clock) {
        var store = new JdbcBookingLifecycleStore(jdbc, tx, locks, (room, start) -> {
            var code = codes.lockForBookingUseDate(room, start);
            return code::matches;
        }, notices);
        return BookingLifecycle.usingPrelockedCode(store, clock);
    }

    @Bean
    SeatRestrictionPort webSeatRestrictions(JdbcTemplate jdbc, BookingCoordinationLocks locks,
            InAppNoticePort notices, NoShowNoticeWriter noShow, Clock clock) {
        return new JdbcSeatRestrictions(jdbc, locks, notices, noShow, clock);
    }

    @Bean
    SeatBookingPort webSeatBookings(JdbcTemplate jdbc, PlatformTransactionManager tx,
            BookingCoordinationLocks locks, SeatAvailabilityFacts facts, Clock clock, BookingLifecycle lifecycle) {
        var bookings = new JdbcSeatBookings(jdbc, tx, locks, facts, clock);
        return new SeatBookingPort() {
            @Override
            public List<Seat> search(String student, Instant start, Instant end, boolean requiresOutlet) {
                try {
                    return bookings.search(student, new SeatBookingWindow(start, end), requiresOutlet).stream()
                            .map(seat -> new Seat(seat.roomId(), seat.seatId(), seat.powerOutlet())).toList();
                } catch (JdbcSeatBookings.BookingRejected rejected) {
                    throw new Rejected(rejected.reason().name());
                }
            }

            @Override
            public String create(String student, String room, String seat, Instant start, Instant end) {
                try {
                    return bookings.create(student, room, seat, new SeatBookingWindow(start, end)).bookingId();
                } catch (JdbcSeatBookings.BookingRejected rejected) {
                    throw new Rejected(rejected.reason().name());
                }
            }

            @Override
            public List<Booking> history(String student) {
                return jdbc.query("""
                        SELECT b.booking_id, b.room_id, b.seat_id, b.starts_at, b.ends_at, b.status,
                               b.checked_in_at, b.cancel_reason, v.occurred_at
                        FROM m1_booking b LEFT JOIN m1_no_show_violation v ON b.booking_id = v.booking_id
                        WHERE b.student_id = ? ORDER BY b.starts_at DESC, b.booking_id
                        """, (row, index) -> {
                    Timestamp checkedIn = row.getTimestamp(7);
                    Timestamp violation = row.getTimestamp(9);
                    return new Booking(row.getString(1), row.getString(2), row.getString(3),
                            row.getTimestamp(4).toInstant(), row.getTimestamp(5).toInstant(), row.getString(6),
                            checkedIn == null ? null : checkedIn.toInstant(), demoCancelReason(row.getString(8)),
                            violation == null ? null : violation.toInstant());
                }, student);
            }

            @Override
            public String checkIn(String student, String bookingId, String code) {
                var result = lifecycle.checkIn(bookingId, student, code);
                if (result != CheckInResult.CHECKED_IN && result != CheckInResult.ALREADY_CHECKED_IN) {
                    throw new Rejected(result.name());
                }
                return result.name();
            }

            @Override
            public int processNoShows(int limit) {
                return lifecycle.handleDueBatch(limit);
            }
        };
    }

    private static String demoCancelReason(String reason) {
        return switch (reason) {
            case "ROOM_APPROVAL" -> "M2_APPROVAL";
            case "REPAIR" -> "M3_REPAIR";
            case null, default -> reason;
        };
    }
}
