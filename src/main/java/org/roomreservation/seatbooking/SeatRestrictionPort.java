package org.roomreservation.seatbooking;

import java.time.Instant;
import java.util.Optional;

/** M2/M3 composition boundary. The caller owns the transaction and the coordination lock. */
public interface SeatRestrictionPort {
    enum Source { M2_APPROVAL, M3_REPAIR }
    record Change(Source source, String sourceId, String roomId, String seatId,
                  Instant start, Instant end, Instant decisionAt) {}

    void lockRepairResource(String room, String seat);
    void apply(Change change);
    void release(Change change);
    Optional<Instant> protectedUseEnd(String room, String seat, Instant at);
}
