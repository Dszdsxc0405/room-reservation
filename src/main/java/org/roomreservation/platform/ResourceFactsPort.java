package org.roomreservation.platform;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/** D-owned identity, resource and policy facts consumed by the business modules. */
public interface ResourceFactsPort {
    enum Role { STUDENT, STAFF, ROOM_ADMIN, SYSTEM_ADMIN, TECHNICIAN }
    record Actor(String id, String name, Role role, String department, PlatformFacts.UserKind kind,
                 java.util.Set<PlatformFacts.Role> roles) {}
    record Seat(String id, String label, boolean powerOutlet, boolean active) {}
    record Room(String id, String name, String department, List<Seat> seats) {
        public Room { seats = List.copyOf(seats); }
    }

    Optional<Actor> actor(String id);
    Optional<Room> room(String id);
    List<Room> rooms();
    boolean canManageRoom(String actor, String room);
    boolean allowsTechnician(String actor, String room);
    boolean open(String room, Instant start, Instant end);
    int personalMaxHours();
    int roomMaxHours();
    ZoneId schoolZone();

    boolean seatAvailable(String roomId, String seatId, Instant start, Instant end);
}
