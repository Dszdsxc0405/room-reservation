package org.roomreservation.seatbooking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** M1 booking facts for one room and school use date. The caller must hold a consistent snapshot. */
public interface BookingReports {
    record Fact(String id, String studentId, String seatId, LocalDate useDate, Instant start, Instant end,
                Instant checkedInAt, String cancelReason, Instant violationAt) {}
    List<Fact> page(String actor, String room, LocalDate date, int page, int size);
}
