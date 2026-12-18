package org.roomreservation.platform;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * D's authoritative resource, policy, identity and authorization facts.
 *
 * <p>Inside a read-write transaction every read takes a share lock on the rows it returns and
 * keeps it until commit, so a concurrent D change cannot slip between a module's check and its
 * write. Outside a transaction, or in a read-only one, results are plain snapshots for display.
 */
public interface PlatformFacts {
    enum UserKind { STUDENT, STAFF }

    enum Role { SYSTEM_ADMIN, ROOM_ADMIN, TECHNICIAN }

    record Actor(String userId, String displayName, UserKind kind, String department, Set<Role> roles) {
        public Actor {
            roles = Set.copyOf(roles);
        }

        public boolean has(Role role) {
            return roles.contains(role);
        }
    }

    /** A null department denotes a campus-wide room. */
    record Room(String roomId, String code, String name, String department, boolean active,
                LocalTime opensAt, LocalTime closesAt) {}

    record Seat(String roomId, String seatId, String code, boolean powerOutlet, boolean active) {}

    record SchoolPolicy(ZoneId zone, int personalMaxHours, int roomMaxHours) {}

    /** Active accounts only. */
    Optional<Actor> actor(String userId);

    Optional<Room> room(String roomId);

    List<Room> rooms();

    Optional<Seat> seat(String roomId, String seatId);

    List<Seat> seats(String roomId);

    SchoolPolicy policy();

    /** Whether the active room is open for the entire interval on one local school day. */
    boolean isOpen(String roomId, Instant start, Instant end);

    /** ROOM_ADMIN and TECHNICIAN need both the role and an explicit grant for the room. */
    boolean hasRoomGrant(String userId, String roomId, Role role);

    /** Active users that currently hold the role. */
    List<String> usersWithRole(Role role);

    Room schedule(Room room, Instant at);

    boolean retired(String roomId, String seatId, Instant at);

    List<Seat> seatsAt(String roomId, Instant at);

    boolean seatAvailable(String roomId, String seatId, Instant start, Instant end);
}
