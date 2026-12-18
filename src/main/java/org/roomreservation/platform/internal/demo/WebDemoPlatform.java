package org.roomreservation.platform.internal.demo;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.roomreservation.platform.AuthenticationPort;
import org.roomreservation.platform.DailyRoomCodeFacts;
import org.roomreservation.platform.InboxPort;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.ResourceFactsPort;
import org.roomreservation.platform.internal.persistence.JdbcDailyRoomCodeFacts;
import org.roomreservation.platform.internal.persistence.JdbcRoomOperations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@Import(JdbcRoomOperations.class)
@Profile("web-demo")
class WebDemoPlatform {
    @Bean
    ResourceFactsPort webDemoResources(PlatformFacts facts, Clock clock) {
        return new FixtureResources(facts, clock);
    }

    @Bean
    AuthenticationPort webDemoAuthentication(ResourceFactsPort resources) {
        return (username, password) -> "demo".equals(password) && username != null
                && List.of("student", "student2", "staff", "room-admin", "system-admin", "technician").contains(username)
                ? resources.actor(username) : Optional.empty();
    }

    @Bean
    DailyRoomCodeFacts webDemoCodes(JdbcTemplate jdbc, Clock clock) {
        return new JdbcDailyRoomCodeFacts(jdbc, clock.getZone());
    }

    @Bean
    InboxPort webDemoInbox(JdbcTemplate jdbc) {
        return actor -> jdbc.query("""
                SELECT i.notice_id, i.content, n.triggered_at
                FROM d_in_app_inbox i JOIN d_in_app_notice n USING (notice_id)
                WHERE i.recipient_id = ? ORDER BY n.triggered_at DESC, i.notice_id DESC
                """, (row, index) -> new InboxPort.Message(row.getLong(1), row.getString(2),
                row.getTimestamp(3).toInstant()), actor);
    }

    private record FixtureResources(PlatformFacts facts, Clock clock) implements ResourceFactsPort {
        @Override public Optional<Actor> actor(String id) {
            return facts.actor(id).map(person -> {
                Role role = person.has(PlatformFacts.Role.SYSTEM_ADMIN) ? Role.SYSTEM_ADMIN
                        : person.has(PlatformFacts.Role.ROOM_ADMIN) ? Role.ROOM_ADMIN
                        : person.has(PlatformFacts.Role.TECHNICIAN) ? Role.TECHNICIAN
                        : Role.valueOf(person.kind().name());
                return new Actor(id, person.displayName(), role, person.department(), person.kind(), person.roles());
            });
        }

        @Override public Optional<Room> room(String id) {
            return facts.room(id).filter(PlatformFacts.Room::active).map(this::view);
        }

        private Room view(PlatformFacts.Room room) {
            return new Room(room.roomId(), room.name(), room.department(),
                    facts.seatsAt(room.roomId(), clock.instant()).stream()
                            .map(s -> new Seat(s.seatId(), s.code(), s.powerOutlet(), s.active())).toList());
        }

        @Override public List<Room> rooms() {
            return facts.rooms().stream().filter(PlatformFacts.Room::active)
                    .filter(r -> !facts.retired(r.roomId(), null, clock.instant())).map(this::view).toList();
        }
        @Override public int personalMaxHours() { return facts.policy().personalMaxHours(); }
        @Override public int roomMaxHours() { return facts.policy().roomMaxHours(); }
        @Override public ZoneId schoolZone() { return facts.policy().zone(); }
        @Override public boolean canManageRoom(String actor, String room) {
            return facts.hasRoomGrant(actor, room, PlatformFacts.Role.ROOM_ADMIN);
        }
        @Override public boolean allowsTechnician(String actor, String room) {
            return facts.hasRoomGrant(actor, room, PlatformFacts.Role.TECHNICIAN);
        }
        @Override public boolean open(String room, Instant start, Instant end) {
            return facts.isOpen(room, start, end);
        }
        @Override public boolean seatAvailable(String room, String seat, Instant start, Instant end) {
            return facts.seatAvailable(room, seat, start, end);
        }
    }
}
