package org.roomreservation.platform.internal.persistence;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.NoSuchElementException;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Role;
import org.roomreservation.platform.RoomOperations;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public class JdbcRoomOperations implements RoomOperations {
    private final JdbcTemplate jdbc;
    private final PlatformFacts facts;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public JdbcRoomOperations(JdbcTemplate jdbc, PlatformFacts facts, ObjectProvider<Clock> clocks) {
        this.jdbc = jdbc;
        this.facts = facts;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public void authorize(String actor, String room) {
        if (room == null || room.isBlank()) throw new IllegalArgumentException("请选择教室");
        if (!facts.actor(actor).orElseThrow(SecurityException::new).has(Role.SYSTEM_ADMIN)
                && !facts.hasRoomGrant(actor, room, Role.ROOM_ADMIN)) {
            throw new SecurityException("没有该教室的查看权限");
        }
        facts.room(room).orElseThrow(NoSuchElementException::new);
    }

    @Override
    public List<Entry> history(String actor, String room, int page) {
        authorize(actor, room);
        if (page < 0) throw new IllegalArgumentException("页码无效");
        return jdbc.query("""
                SELECT op.operation_id, op.actor_id, op.payload::jsonb->>'action',
                    op.payload::jsonb->>'seatId', op.created_at, p.effective_at, op.payload::jsonb->>'planId'
                FROM d_management_operation op LEFT JOIN d_management_plan p ON p.id=op.operation_id
                WHERE op.payload::jsonb->>'roomId'=? AND op.payload::jsonb->>'action'
                    NOT IN ('GRANT_ROLE','REVOKE_ROLE','LIMITS')
                ORDER BY op.created_at DESC, op.operation_id LIMIT 50 OFFSET ?
                """, (rs, i) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getTimestamp(5).toInstant(), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                rs.getString(7)), room, 50L * page);
    }

    private List<LocalDate> displayDays() {
        var now = clock.instant().atZone(facts.policy().zone());
        LocalDate today = now.toLocalDate();
        return now.toLocalTime().isBefore(LocalTime.of(23, 55))
                ? List.of(today) : List.of(today, today.plusDays(1));
    }

    @Scheduled(fixedDelay = 30000)
    public void publish() {
        for (var date : displayDays()) {
            var missing = jdbc.queryForList("""
                    SELECT room_id FROM d_room r WHERE status='ACTIVE'
                    AND NOT EXISTS (SELECT FROM d_daily_room_code c WHERE c.room_id=r.room_id AND use_local_date=?)
                    AND NOT EXISTS (SELECT FROM d_management_plan p WHERE p.room_id=r.room_id AND p.kind='RETIRE_ROOM'
                        AND p.cancelled_at IS NULL AND p.effective_at < ?)
                    ORDER BY room_id
                    """, String.class, date, java.sql.Timestamp.from(date.atStartOfDay(facts.policy().zone()).toInstant()));
            for (String room : missing) ensureCode(room, date);
        }
    }

    @Override
    public List<Code> display(String actor, String room) {
        authorize(actor, room);
        var zone = facts.policy().zone();
        return displayDays().stream()
                .filter(date -> !facts.retired(room, null, date.atStartOfDay(zone).toInstant().minusNanos(1000)))
                .map(date -> new Code(date, ensureCode(room, date))).toList();
    }

    private String ensureCode(String room, LocalDate date) {
        var current = jdbc.queryForList("SELECT code_value FROM d_daily_room_code WHERE room_id=? AND use_local_date=?",
                String.class, room, date);
        if (!current.isEmpty()) return current.getFirst();
        // Serialize publication only on a miss. Never change a code already shown on a screen.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(71249303)");
        String value;
        do {
            value = Integer.toString(random.nextInt(10_000_000, 100_000_000));
        } while (jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM d_daily_room_code WHERE code_value=? AND use_local_date BETWEEN ? AND ?)
                """, Boolean.class, value, date.minusDays(1), date.plusDays(1)));
        jdbc.update("""
                INSERT INTO d_daily_room_code(room_id,use_local_date,code_value) VALUES (?,?,?)
                ON CONFLICT DO NOTHING
                """, room, date, value);
        return jdbc.queryForObject("SELECT code_value FROM d_daily_room_code WHERE room_id=? AND use_local_date=?",
                String.class, room, date);
    }
}
