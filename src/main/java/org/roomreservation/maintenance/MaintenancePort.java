package org.roomreservation.maintenance;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** M3 的公开应用接口。用户身份来自受信任的入口。 */
public interface MaintenancePort {
    sealed interface Resource permits RoomRef, SeatRef {
        String roomId();
    }

    record RoomRef(String roomId) implements Resource {
        public RoomRef { requireText(roomId); }
    }

    record SeatRef(String roomId, String seatId) implements Resource {
        public SeatRef {
            requireText(roomId);
            requireText(seatId);
        }
    }

    enum Action { REPORT, VIEW, ASSIGN, START, PROGRESS, COMPLETE, INSPECT, CANCEL, EVALUATE }

    record View(UUID id, Resource resource, String state, String reporter, String description,
                String technician, Instant reportedAt, Instant repairStartedAt, int round, boolean escalated,
                List<Event> history) {
        public View { history = List.copyOf(history); }
    }
    record Event(String action, String actor, String detail, Instant at) {}
    record Restrictions(boolean roomBlocked, List<String> unavailableSeats) {
        public Restrictions { unavailableSeats = List.copyOf(unavailableSeats); }
    }

    View report(UUID operationId, Resource resource, String actor, String description);
    View find(UUID id, String actor);
    List<View> visibleInRoom(String roomId, String actor);
    Restrictions restrictions(String roomId);
    View assign(UUID id, String administrator, String technician);
    View start(UUID id, String technician);
    View progress(UUID id, String technician, String detail);
    View complete(UUID id, String technician, String detail);
    View inspect(UUID id, String administrator, boolean passed, String detail);
    View cancel(UUID id, String reporter);
    View evaluate(UUID id, String reporter, String feedback);

    static void requireText(String value) {
        if (Objects.requireNonNull(value).isBlank()) throw new IllegalArgumentException("缺少必填内容");
    }
}
