package org.roomreservation.platform;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** D reads with server-side room authorization, including retired resources. */
public interface RoomOperations {
    record Code(LocalDate useDate, String value) {}
    record Entry(String id, String actorId, String action, String seatId, Instant createdAt,
                 Instant effectiveAt, String planId) {}

    List<Code> display(String actor, String room);
    List<Entry> history(String actor, String room, int page);
    void authorize(String actor, String room);
}
