package org.roomreservation.seatbooking.internal.application;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class SeatBookingWindowTest {
    private static final SeatAvailabilityFacts.Policy POLICY =
            new SeatAvailabilityFacts.Policy(ZoneId.of("Asia/Shanghai"), 4);

    @Test
    void thirdLocalDayOpensAtMidnight() {
        var sunday = window("2026-11-22T02:00:00Z", "2026-11-22T03:00:00Z");
        assertFalse(sunday.allowedAt(Instant.parse("2026-11-18T15:59:59Z"), POLICY));
        assertTrue(sunday.allowedAt(Instant.parse("2026-11-18T16:00:00Z"), POLICY));
    }

    @Test
    void enforcesStartDurationAndLocalDayBoundaries() {
        Instant at = Instant.parse("2026-11-19T01:00:00Z");
        assertFalse(window("2026-11-19T01:00:00Z", "2026-11-19T02:00:00Z").allowedAt(at, POLICY));
        assertTrue(window("2026-11-19T02:00:00Z", "2026-11-19T06:00:00Z").allowedAt(at, POLICY));
        assertFalse(window("2026-11-19T02:00:00Z", "2026-11-19T07:00:00Z").allowedAt(at, POLICY));
        assertFalse(window("2026-11-19T02:30:00Z", "2026-11-19T03:30:00Z").allowedAt(at, POLICY));
        assertFalse(window("2026-11-19T15:00:00Z", "2026-11-19T16:00:00Z").allowedAt(at, POLICY));
    }

    private static SeatBookingWindow window(String start, String end) {
        return new SeatBookingWindow(Instant.parse(start), Instant.parse(end));
    }
}
