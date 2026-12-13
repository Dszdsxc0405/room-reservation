package org.roomreservation.platform.internal.demo;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.roomreservation.platform.AuthenticationPort;
import org.roomreservation.platform.DailyRoomCodeFacts;
import org.roomreservation.platform.InboxPort;
import org.roomreservation.platform.LockedDailyRoomCode;
import org.roomreservation.platform.ResourceFactsPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@Profile("web-demo")
class WebDemoPlatform {
    @Bean
    ResourceFactsPort webDemoResources() {
        return new FixtureResources();
    }

    @Bean
    AuthenticationPort webDemoAuthentication(ResourceFactsPort resources) {
        return (username, password) -> "demo".equals(password) ? resources.actor(username) : Optional.empty();
    }

    @Bean
    DailyRoomCodeFacts webDemoCodes(ResourceFactsPort resources) {
        return (room, start) -> {
            var day = start.atZone(resources.schoolZone()).toLocalDate();
            String value = room + "-" + day;
            return new LockedDailyRoomCode() {
                @Override public String roomId() { return room; }
                @Override public java.time.LocalDate useDate() { return day; }
                @Override public long revision() { return 1; }
                @Override public boolean matches(String code) { return value.equals(code); }
            };
        };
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

    private static final class FixtureResources implements ResourceFactsPort {
        private final List<Actor> people = List.of(
                new Actor("student", "陈同学", Role.STUDENT, "计算机学院"),
                new Actor("student2", "林同学", Role.STUDENT, "外语学院"),
                new Actor("staff", "周老师", Role.STAFF, null),
                new Actor("room-admin", "教室管理员", Role.ROOM_ADMIN, null),
                new Actor("system-admin", "系统管理员", Role.SYSTEM_ADMIN, null),
                new Actor("technician", "维修员", Role.TECHNICIAN, null));

        private final List<Room> catalogue = List.of(
                new Room("library", "图书馆自习室", null, List.of(
                        new Seat("A01", "A01", true), new Seat("A02", "A02", false),
                        new Seat("A03", "A03", true))),
                new Room("science", "计算机学院自习室", "计算机学院", List.of(
                        new Seat("B01", "B01", true), new Seat("B02", "B02", false))));

        @Override public Optional<Actor> actor(String id) {
            return people.stream().filter(actor -> actor.id().equals(id)).findFirst();
        }

        @Override public Optional<Room> room(String id) {
            return catalogue.stream().filter(room -> room.id().equals(id)).findFirst();
        }

        @Override public List<Room> rooms() { return catalogue; }
        @Override public int personalMaxHours() { return 4; }
        @Override public int roomMaxHours() { return 8; }
        @Override public ZoneId schoolZone() { return ZoneId.of("Asia/Shanghai"); }

        @Override public boolean canManageRoom(String actor, String room) {
            return room(room).isPresent() && actor(actor).isPresent() && actor.equals("room-admin");
        }

        @Override public boolean allowsTechnician(String actor, String room) {
            return room(room).isPresent() && "technician".equals(actor);
        }

        @Override public boolean open(String room, Instant start, Instant end) {
            var localStart = start.atZone(schoolZone());
            var localEnd = end.atZone(schoolZone());
            return room(room).isPresent() && localStart.toLocalDate().equals(localEnd.toLocalDate())
                    && !localStart.toLocalTime().isBefore(LocalTime.of(8, 0))
                    && !localEnd.toLocalTime().isAfter(LocalTime.of(22, 0));
        }
    }
}
