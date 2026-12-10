package org.roomreservation.seatbooking.internal.application;

import java.time.Clock;
import java.time.Instant;

/** Public composition point for M1's package-private BP-02 lifecycle. */
public final class CheckInService {
    /** D's code check for the booking's use date. */
    @FunctionalInterface
    public interface CodeCheck {
        boolean isValid(String roomId, Instant bookingStart, String submittedCode, Instant decisionAt);
    }

    private final BookingLifecycle lifecycle;

    public CheckInService(BookingLifecycleStore store, CodeCheck codes, Clock clock) {
        this.lifecycle = new BookingLifecycle(store, codes::isValid, clock);
    }

    public String checkIn(String bookingId, String studentId, String code) {
        return lifecycle.checkIn(bookingId, studentId, code).name();
    }

    public int handleDueNoShows(int limit) {
        return lifecycle.handleDueBatch(limit);
    }
}
