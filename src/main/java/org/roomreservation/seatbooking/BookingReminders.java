package org.roomreservation.seatbooking;

import java.time.Instant;

/** Process reminder instants crossed when the simulated school clock advances. */
public interface BookingReminders {
    void advance(Instant previous, Instant now);
}
