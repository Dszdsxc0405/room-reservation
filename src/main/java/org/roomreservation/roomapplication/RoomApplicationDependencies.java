package org.roomreservation.roomapplication;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.roomapplication.RoomApplications.State;

/** Ports implemented by adapters to the public APIs of A, E and M3. */
public final class RoomApplicationDependencies {
    private RoomApplicationDependencies() {}

    public interface Policy {
        /** For mutations, hold current D identity, resource and policy read locks until commit. */
        Eligibility eligibility(String applicant, Slot slot);

        /** For mutations, hold current D authorization read locks until commit. */
        boolean canReview(String reviewer, String roomId, State stage);
    }

    public enum ApplicantKind { STUDENT, STAFF, OTHER }

    /** A null room department denotes a campus-wide room. */
    public record Eligibility(ApplicantKind kind, String applicantDepartment, boolean roomExists,
                              String roomDepartment, boolean open, int maxHours, List<String> retiredSeats) {
        public Eligibility {
            retiredSeats = List.copyOf(retiredSeats);
        }
    }

    public interface Repairs {
        RepairStatus status(Slot slot);
    }

    public record RepairStatus(boolean roomBlocked, List<String> unavailableSeats) {
        public RepairStatus {
            unavailableSeats = List.copyOf(unavailableSeats);
        }
    }

    public interface Seats {
        /** Acquire M1's exclusive room lock before any room mutation or application row lock. */
        void lockRoom(String roomId);

        /**
         * Check seat occupancy, apply this source's restriction, cancel conflicting future
         * bookings and enqueue their notices without recording violations. Join the transaction,
         * deduplicate by operationId + stepId, and throw on failure.
         */
        void restrict(SeatChange change);

        /** Remove only this application's restriction in the same transaction. */
        void release(SeatChange change);
    }

    public record SeatChange(UUID operationId, String stepId, UUID applicationId, Slot slot,
                             String actor, String reason, Instant at) {}
}
