package org.roomreservation.platform;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.roomreservation.platform.PlatformFacts.*;

public interface Management {
    enum Action {
        CREATE_ROOM, UPDATE_ROOM, CREATE_SEAT, UPDATE_SEAT, LIMITS,
        GRANT_ROLE, REVOKE_ROLE, GRANT_ROOM, REVOKE_ROOM,
        CLOSE, RESTORE, HOURS, RETIRE_ROOM, SUSPEND_SEAT, RESTORE_SEAT, RETIRE_SEAT, CANCEL_PLAN
    }

    record Command(UUID operationId, Action action, String roomId, String seatId, String code,
                   String name, String department, Boolean powerOutlet, String userId, Role role,
                   Integer personalMaxHours, Integer roomMaxHours, LocalTime opensAt, LocalTime closesAt,
                   Instant effectiveAt, String planId) {}

    record Grant(String roomId, String userId, Role role) {}
    record Plan(String id, String roomId, String seatId, Action kind, Instant effectiveAt,
                LocalTime opensAt, LocalTime closesAt) {}
    record Snapshot(List<Room> rooms, List<Seat> seats, SchoolPolicy policy, List<Actor> staff,
                    List<Grant> grants, List<Plan> plans, boolean systemAdmin,
                    List<String> retiredRooms, List<String> retiredSeats) {}

    Snapshot read(String actor, Instant now);

    /** Only a newly applied schedule change needs downstream effects. */
    Plan save(String actor, Command command, Instant now);
}
