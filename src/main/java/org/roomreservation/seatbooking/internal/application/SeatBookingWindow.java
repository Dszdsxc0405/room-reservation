package org.roomreservation.seatbooking.internal.application;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Objects;

public record SeatBookingWindow(Instant start, Instant end) {
    public SeatBookingWindow {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("Booking start must precede end");
        }
    }

    public boolean allowedAt(Instant at, SeatAvailabilityFacts.Policy policy) {
        ZonedDateTime localStart = start.atZone(policy.schoolZone());
        ZonedDateTime localEnd = end.atZone(policy.schoolZone());
        var today = at.atZone(policy.schoolZone()).toLocalDate();
        var useDate = localStart.toLocalDate();
        var length = Duration.between(start, end);
        // BP-01 AC-27 treats the start instant itself as an already-started slot.
        return start.isAfter(at)
                && !useDate.isBefore(today)
                && !useDate.isAfter(today.plusDays(3))
                && useDate.equals(localEnd.toLocalDate())
                && onTheHour(localStart)
                && onTheHour(localEnd)
                && length.toSeconds() % 3600 == 0
                && length.compareTo(Duration.ofHours(policy.maxBookingHours())) <= 0;
    }

    private static boolean onTheHour(ZonedDateTime time) {
        return time.getMinute() == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }
}
