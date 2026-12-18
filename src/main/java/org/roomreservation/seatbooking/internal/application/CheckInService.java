package org.roomreservation.seatbooking.internal.application;

import java.time.Clock;

/** Public composition point for M1's package-private BP-02 lifecycle. */
public final class CheckInService {
    private final BookingLifecycle lifecycle;

    public CheckInService(BookingLifecycleStore store, Clock clock) {
        this.lifecycle = BookingLifecycle.usingPrelockedCode(store, clock);
    }

    public String checkIn(String bookingId, String studentId, String code) {
        return lifecycle.checkIn(bookingId, studentId, code).name();
    }

    public int handleDueNoShows(int limit) {
        return lifecycle.handleDueBatch(limit);
    }
}
