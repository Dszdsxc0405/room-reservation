package org.roomreservation.seatbooking.internal.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Role;
import org.roomreservation.seatbooking.BookingReports;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Lazy
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcBookingReports implements BookingReports {
    private final JdbcTemplate jdbc;
    private final PlatformFacts facts;

    public JdbcBookingReports(JdbcTemplate jdbc, PlatformFacts facts) {
        this.jdbc = jdbc;
        this.facts = facts;
    }

    @Override
    public List<Fact> page(String actor, String room, LocalDate date, int page, int size) {
        if (room == null || room.isBlank() || date == null || page < 0 || size < 1 || size > 500) {
            throw new IllegalArgumentException("教室、日期或分页范围无效");
        }
        if (!facts.actor(actor).orElseThrow(SecurityException::new).has(Role.SYSTEM_ADMIN)
                && !facts.hasRoomGrant(actor, room, Role.ROOM_ADMIN)) {
            throw new SecurityException("无权查询该教室的个人预约");
        }
        return jdbc.query("""
                SELECT booking_id, student_id, seat_id, starts_at, ends_at, checked_in_at, cancel_reason, occurred_at
                FROM m1_booking LEFT JOIN m1_no_show_violation USING(booking_id)
                WHERE room_id=? AND use_local_date=? ORDER BY starts_at, booking_id LIMIT ? OFFSET ?
                """, (rs, i) -> new Fact(rs.getString(1), rs.getString(2), rs.getString(3), date,
                instant(rs.getTimestamp(4)), instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6)),
                rs.getString(7), instant(rs.getTimestamp(8))), room, date, size, (long) page * size);
    }

    private static Instant instant(Timestamp time) {
        return time == null ? null : time.toInstant();
    }
}
