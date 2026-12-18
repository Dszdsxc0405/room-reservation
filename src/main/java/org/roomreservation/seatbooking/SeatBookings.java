package org.roomreservation.seatbooking;

import java.time.Instant;
import java.util.List;

/**
 * M1 student entry point (BP-01/BP-02). The student ID always comes from the authenticated
 * principal. Business rejections surface as IllegalArgumentException (invalid window),
 * SecurityException (not eligible) or IllegalStateException (occupied or wrong state).
 */
public interface SeatBookings {
    record SeatOption(String roomId, String seatId, boolean powerOutlet) {}

    record BookingView(String bookingId, String roomId, String seatId, Instant start, Instant end,
                       String status, Instant checkedInAt, String cancelReason, Instant violationAt) {}

    List<SeatOption> search(String studentId, Instant start, Instant end, boolean requiresOutlet);

    String book(String studentId, String roomId, String seatId, Instant start, Instant end);

    List<BookingView> mine(String studentId);

    /** Returns the M1 check-in result name, for example CHECKED_IN or OUTSIDE_WINDOW. */
    String checkIn(String bookingId, String studentId, String code);
}
