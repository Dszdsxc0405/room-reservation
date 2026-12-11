package org.roomreservation.seatbooking;

import java.time.Instant;
import java.util.List;

/** M1 web-facing operations. Actor IDs must come from the server's authenticated principal. */
public interface SeatBookingPort {
    record Seat(String roomId, String seatId, boolean powerOutlet) {}
    record Booking(String id, String roomId, String seatId, Instant start, Instant end,
                   String status, Instant checkedInAt, String cancelReason, Instant violationAt) {}

    List<Seat> search(String student, Instant start, Instant end, boolean requiresOutlet);
    String create(String student, String room, String seat, Instant start, Instant end);
    List<Booking> history(String student);
    String checkIn(String student, String bookingId, String code);
    int processNoShows(int limit);

    final class Rejected extends RuntimeException {
        public Rejected(String code) { super(code); }
    }
}
