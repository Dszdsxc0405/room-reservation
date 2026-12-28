package org.roomreservation.seatbooking;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;

/**
 * M1's write entry point for M2 and M3 (contract 16, section 2). Every method joins the caller's
 * transaction: the restriction, the booking cancellations and their notices commit or roll back
 * together with the caller's own state change.
 */
public interface SeatRestrictionPort {
    enum SourceType { M2_APPROVAL, M3_REPAIR }

    record Source(SourceType type, String id) {
        public Source {
            Objects.requireNonNull(type, "type");
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Source ID is required");
        }
    }

    /** A null seat means the whole room. */
    record Target(String roomId, String seatId) {
        public Target {
            if (roomId == null || roomId.isBlank() || (seatId != null && seatId.isBlank())) {
                throw new IllegalArgumentException("Invalid restriction target");
            }
        }
    }

    /**
     * M2_APPROVAL needs a future whole-room interval; M3_REPAIR is immediate and open-ended
     * (start and end null). The business operation ID keys notices so retries do not duplicate them.
     */
    record Apply(String businessOperationId, Source source, Target target, Instant start, Instant end,
                 String actorId) {
        public Apply {
            if (businessOperationId == null || businessOperationId.isBlank()) {
                throw new IllegalArgumentException("Business operation ID is required");
            }
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(target, "target");
            if (actorId == null || actorId.isBlank()) throw new IllegalArgumentException("Actor is required");
            switch (source.type()) {
                case M2_APPROVAL -> {
                    if (target.seatId() != null || start == null || end == null || !start.isBefore(end)) {
                        throw new IllegalArgumentException("An approval restricts a whole room for a finite interval");
                    }
                }
                case M3_REPAIR -> {
                    if (start != null || end != null) {
                        throw new IllegalArgumentException("A repair restriction is immediate and open-ended");
                    }
                }
            }
        }
    }

    /** Bookings this application cancelled, including a no-show catch-up for a repair. */
    record Effect(Source source, List<String> cancelledBookingIds, boolean replay) {
        public Effect {
            cancelledBookingIds = List.copyOf(cancelledBookingIds);
        }
    }

    /** D passes an immutable plan ID and its coverage predicate under the room lock. */
    void applyManagementChange(String operationId, String roomId, String seatId, Instant effectiveAt,
                               Instant now, String actorId, boolean temporarySeat, boolean roomClosure,
                               BiPredicate<Instant, Instant> conflicts);

    /** Retain history when the original D plan is withdrawn. */
    void releaseManagementChange(String operationId, String roomId, String seatId, Instant now);

    Effect apply(Apply command);

    /** Releases only this source. Cancelled bookings are not restored. */
    void release(Source source, Target target, String actorId);

    /** Latest end of a checked-in booking in use now on the room (any seat) or the seat. */
    Optional<Instant> protectedUseEnd(Target target, Instant at);

    /** Coordination locks for callers that change room or seat state (contract 16, section 4). */
    void lock(Target target);
}
