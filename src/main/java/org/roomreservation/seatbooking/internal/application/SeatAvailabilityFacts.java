package org.roomreservation.seatbooking.internal.application;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/** M1's view of D's authoritative facts. The production adapter belongs at the module boundary. */
public interface SeatAvailabilityFacts {
    record Policy(ZoneId schoolZone, int maxBookingHours) {
        public Policy {
            if (schoolZone == null || maxBookingHours < 1) {
                throw new IllegalArgumentException("Invalid school booking policy");
            }
        }
    }

    record Seat(String roomId, String seatId, boolean powerOutlet) {}

    @FunctionalInterface
    interface LockedSeatFacts {
        /**
         * At the service decision time, check the locked student's eligibility and visibility for
         * the exact seat, its room and registration, and opening for the entire requested interval.
         * Empty means business rejection.
         */
        Optional<Policy> policyIfEligible(Instant decisionAt);
    }

    /** Verify student identity and load the current personal booking policy. */
    Policy policyForStudent(String studentId, Instant at);

    /** Return seats currently open for the entire interval and visible to this student. */
    List<Seat> eligibleSeats(String studentId, Instant start, Instant end, Instant at);

    /**
     * Lock the current authorization, resource and policy facts in the caller's transaction.
     * The returned evaluator runs after lock acquisition, with the locks held until commit.
     * Infrastructure failure must propagate.
     */
    LockedSeatFacts lockSeatFacts(String studentId, String roomId, String seatId,
                                  Instant start, Instant end);
}
