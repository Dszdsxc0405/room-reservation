package org.roomreservation.roomapplication;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.UUID;

/** Internal entry point. The caller supplies an authenticated user or a trusted module command. */
public interface RoomApplications {
    enum State {
        ROOM_REVIEW, SYSTEM_REVIEW, APPROVED, REJECTED, WITHDRAWN, EXPIRED, REVOKED, CANCELLED;

        public boolean pending() {
            return this == ROOM_REVIEW || this == SYSTEM_REVIEW;
        }
    }

    enum Disruption { ROOM_REPAIR, OPENING_CHANGE }

    record Slot(String roomId, Instant start, Instant end) {
        public Slot {
            if (roomId == null || roomId.isBlank() || start == null || end == null || !start.isBefore(end)) {
                throw new IllegalArgumentException("Expected a room and a nonempty time interval");
            }
        }
    }

    record Application(UUID id, String applicant, Slot slot, String purpose, State state,
                       Instant deadline, String reason, List<String> unavailableSeats) {
        public Application {
            unavailableSeats = List.copyOf(unavailableSeats);
        }
    }

    record Invalidation(UUID operationId, Slot affected, Disruption reason, String actor) {}

    /** D passes an immutable plan ID and its coverage predicate under the room lock. */
    void applyManagementChange(String operationId, String roomId, String seatId, Instant effectiveAt,
                               Instant now, String actorId, boolean temporarySeat, BiPredicate<Instant, Instant> conflicts);

    Application submit(UUID id, String applicant, Slot slot, String purpose);

    Application get(UUID id, String actor);

    List<Application> forApplicant(String applicant);

    List<Application> pendingForRoom(String roomId, String reviewer, State stage);

    Application review(UUID id, String reviewer, State expectedStage, boolean approve);

    Application withdraw(UUID id, String applicant);

    /** Trusted D/M3 command. Join the transaction that records the closure or repair. */
    List<UUID> invalidate(Invalidation command);

    /** End of current approved use, for M3 before entering repair. */
    Optional<Instant> activeUntil(String roomId);

    /** Caller already holds the room coordination lock, shared or exclusive. */
    Optional<Instant> activeUntilUnderRoomLock(String roomId, Instant at);
}
