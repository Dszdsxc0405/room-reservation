package org.roomreservation.seatbooking.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.roomreservation.seatbooking.SeatBookings;
import org.roomreservation.seatbooking.internal.application.CheckInService;
import org.roomreservation.seatbooking.internal.application.SeatBookingWindow;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings.BookingRejected;
import org.springframework.jdbc.core.JdbcTemplate;

final class SeatBookingFacade implements SeatBookings {
    private final JdbcSeatBookings bookings;
    private final CheckInService checkIns;
    private final JdbcTemplate jdbc;

    SeatBookingFacade(JdbcSeatBookings bookings, CheckInService checkIns, JdbcTemplate jdbc) {
        this.bookings = Objects.requireNonNull(bookings);
        this.checkIns = Objects.requireNonNull(checkIns);
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    @Override
    public List<SeatOption> search(String studentId, Instant start, Instant end, boolean requiresOutlet) {
        try {
            return bookings.search(studentId, new SeatBookingWindow(start, end), requiresOutlet).stream()
                    .map(seat -> new SeatOption(seat.roomId(), seat.seatId(), seat.powerOutlet()))
                    .toList();
        } catch (BookingRejected rejected) {
            throw translate(rejected);
        }
    }

    @Override
    public String book(String studentId, String roomId, String seatId, Instant start, Instant end) {
        try {
            return bookings.create(studentId, roomId, seatId, new SeatBookingWindow(start, end)).bookingId();
        } catch (BookingRejected rejected) {
            throw translate(rejected);
        }
    }

    @Override
    public List<BookingView> mine(String studentId) {
        return jdbc.query("""
                SELECT booking_id, room_id, seat_id, starts_at, ends_at, status, checked_in_at, cancel_reason, occurred_at
                FROM m1_booking LEFT JOIN m1_no_show_violation USING (booking_id)
                WHERE student_id = ? ORDER BY starts_at DESC, booking_id
                """, (rs, i) -> new BookingView(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getTimestamp(4).toInstant(), rs.getTimestamp(5).toInstant(), rs.getString(6),
                instant(rs.getTimestamp(7)), rs.getString(8), instant(rs.getTimestamp(9))), studentId);
    }

    @Override
    public String checkIn(String bookingId, String studentId, String code) {
        return checkIns.checkIn(bookingId, studentId, code);
    }

    private static RuntimeException translate(BookingRejected rejected) {
        return switch (rejected.reason()) {
            case INVALID_WINDOW -> new IllegalArgumentException("INVALID_WINDOW");
            case NOT_ELIGIBLE -> new SecurityException("NOT_ELIGIBLE");
            case OCCUPIED -> new IllegalStateException("OCCUPIED");
        };
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
