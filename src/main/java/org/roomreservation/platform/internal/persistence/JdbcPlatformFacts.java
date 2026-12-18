package org.roomreservation.platform.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.roomreservation.platform.AuditPort;
import org.roomreservation.platform.Management.Action;
import org.roomreservation.platform.Management.Plan;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.UserAccounts;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** D's JDBC facts. Share locks are taken only inside read-write transactions. */
@Repository
@Lazy
public class JdbcPlatformFacts implements PlatformFacts, AuditPort, UserAccounts {
    private final JdbcTemplate jdbc;

    public JdbcPlatformFacts(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    @Override
    public Optional<Actor> actor(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        var rows = jdbc.query("SELECT user_id, display_name, kind, department FROM d_user "
                        + "WHERE user_id = ? AND active" + share(),
                (rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)},
                userId);
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        var roles = EnumSet.noneOf(Role.class);
        jdbc.query("SELECT role FROM d_user_role WHERE user_id = ? ORDER BY role" + share(),
                rs -> { roles.add(Role.valueOf(rs.getString(1))); }, userId);
        return Optional.of(new Actor(row[0], row[1], UserKind.valueOf(row[2]), row[3], roles));
    }

    @Override
    public Optional<Room> room(String roomId) {
        return jdbc.query("SELECT * FROM d_room WHERE room_id = ?" + share(), JdbcPlatformFacts::room, roomId)
                .stream().findFirst();
    }

    @Override
    public List<Room> rooms() {
        return jdbc.query("SELECT * FROM d_room ORDER BY code", JdbcPlatformFacts::room);
    }

    @Override
    public Optional<Seat> seat(String roomId, String seatId) {
        return jdbc.query("SELECT * FROM d_seat WHERE room_id = ? AND seat_id = ?" + share(),
                JdbcPlatformFacts::seat, roomId, seatId).stream().findFirst();
    }

    @Override
    public List<Seat> seats(String roomId) {
        return jdbc.query("SELECT * FROM d_seat WHERE room_id = ? ORDER BY code" + share(),
                JdbcPlatformFacts::seat, roomId);
    }

    @Override
    public SchoolPolicy policy() {
        return jdbc.queryForObject("SELECT school_zone, personal_max_hours, room_max_hours "
                        + "FROM d_school_policy WHERE id = 1" + share(),
                (rs, i) -> new SchoolPolicy(ZoneId.of(rs.getString(1)), rs.getInt(2), rs.getInt(3)));
    }

    @Override
    public boolean isOpen(String roomId, Instant start, Instant end) {
        if (start == null || end == null || !start.isBefore(end)) return false;
        var room = room(roomId).filter(Room::active);
        if (room.isEmpty()) return false;
        ZoneId zone = policy().zone();
        var localStart = start.atZone(zone);
        var localEnd = end.atZone(zone);
        if (!localStart.toLocalDate().equals(localEnd.toLocalDate())) return false;
        Room schedule = room.get();
        Instant cursor = start;
        for (Plan plan : plans(roomId, end)) {
            if (plan.effectiveAt().isAfter(cursor)) {
                if (!covers(schedule, cursor, plan.effectiveAt(), zone)) return false;
                cursor = plan.effectiveAt();
            }
            schedule = apply(schedule, plan);
        }
        return covers(schedule, cursor, end, zone);
    }

    private boolean covers(Room room, Instant start, Instant end, ZoneId zone) {
        return room.active() && !start.atZone(zone).toLocalTime().isBefore(room.opensAt())
                && !end.atZone(zone).toLocalTime().isAfter(room.closesAt());
    }

    @Override
    public Room schedule(Room room, Instant at) {
        if (!room.active()) return room;
        for (Plan plan : plans(room.roomId(), at.plusNanos(1000))) {
            if (!plan.effectiveAt().isAfter(at)) room = apply(room, plan);
        }
        return room;
    }

    private Room apply(Room room, Plan plan) {
        boolean hours = plan.kind() == Action.HOURS;
        boolean active = hours ? room.active() : plan.kind() == Action.RESTORE;
        return new Room(room.roomId(), room.code(), room.name(), room.department(), active,
                hours ? plan.opensAt() : room.opensAt(), hours ? plan.closesAt() : room.closesAt());
    }

    private List<Plan> plans(String roomId, Instant end) {
        return jdbc.query("""
                SELECT * FROM d_management_plan WHERE room_id = ? AND cancelled_at IS NULL
                AND seat_id IS NULL
                AND effective_at < ? ORDER BY effective_at, sequence_no
                """, JdbcPlatformFacts::plan, roomId, Timestamp.from(end));
    }

    static Plan plan(ResultSet rs, int row) throws SQLException {
        return new Plan(rs.getString("id"), rs.getString("room_id"), rs.getString("seat_id"),
                Action.valueOf(rs.getString("kind")), rs.getTimestamp("effective_at").toInstant(),
                rs.getObject("opens_at", LocalTime.class), rs.getObject("closes_at", LocalTime.class));
    }

    @Override
    public boolean retired(String roomId, String seatId, Instant at) {
        return jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM d_management_plan WHERE room_id=?
                    AND seat_id IS NOT DISTINCT FROM CAST(? AS text)
                    AND kind IN ('RETIRE_ROOM','RETIRE_SEAT') AND cancelled_at IS NULL AND effective_at<=?)
                """, Boolean.class, roomId, seatId, Timestamp.from(at));
    }

    @Override
    public List<Seat> seatsAt(String roomId, Instant at) {
        var unavailable = new java.util.HashSet<>(jdbc.queryForList("""
                SELECT seat_id FROM (
                    SELECT DISTINCT ON (seat_id) seat_id, kind FROM d_management_plan
                    WHERE room_id=? AND seat_id IS NOT NULL AND cancelled_at IS NULL AND effective_at<=?
                    ORDER BY seat_id, effective_at DESC, sequence_no DESC
                ) latest WHERE kind <> 'RESTORE_SEAT'
                """, String.class, roomId, Timestamp.from(at)));
        return seats(roomId).stream().map(s -> unavailable.contains(s.seatId())
                ? new Seat(roomId, s.seatId(), s.code(), s.powerOutlet(), false) : s).toList();
    }

    @Override
    public boolean seatAvailable(String roomId, String seatId, Instant start, Instant end) {
        if (!start.isBefore(end) || seat(roomId, seatId).filter(Seat::active).isEmpty()) return false;
        // Evaluate the state at start and every effective change strictly inside [start, end).
        return jdbc.queryForObject("""
                WITH changes AS (
                    SELECT DISTINCT ON (effective_at) effective_at,kind FROM d_management_plan
                    WHERE room_id=? AND seat_id=? AND cancelled_at IS NULL AND effective_at < ?
                    ORDER BY effective_at DESC, sequence_no DESC
                )
                SELECT NOT EXISTS (SELECT FROM changes WHERE kind <> 'RESTORE_SEAT'
                    AND (effective_at > ? OR effective_at=(SELECT max(effective_at) FROM changes WHERE effective_at<=?)))
                """, Boolean.class, roomId, seatId, Timestamp.from(end), Timestamp.from(start), Timestamp.from(start));
    }

    @Override
    public boolean hasRoomGrant(String userId, String roomId, Role role) {
        if (role == Role.SYSTEM_ADMIN) throw new IllegalArgumentException("System administrators have no room grant");
        var actor = actor(userId);
        if (actor.isEmpty() || !actor.get().has(role)) return false;
        return !jdbc.query("SELECT 1 FROM d_room_grant WHERE user_id = ? AND room_id = ? AND role = ?" + share(),
                (rs, i) -> 1, userId, roomId, role.name()).isEmpty();
    }

    @Override
    public List<String> usersWithRole(Role role) {
        return jdbc.queryForList("SELECT r.user_id FROM d_user_role r JOIN d_user u ON u.user_id = r.user_id "
                + "WHERE r.role = ? AND u.active ORDER BY r.user_id", String.class, role.name());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String module, String subjectType, String subjectId, String action, String actorId,
                       Instant at) {
        jdbc.update("""
                INSERT INTO d_audit_log (module, subject_type, subject_id, action, actor_id, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, module, subjectType, subjectId, action, actorId, Timestamp.from(at));
    }

    @Override
    public Optional<String> authenticate(String userId, String password) {
        if (userId == null || password == null) return Optional.empty();
        var hashes = jdbc.queryForList("SELECT password_hash FROM d_user WHERE user_id = ? AND active",
                String.class, userId);
        if (hashes.isEmpty() || !PasswordHashes.matches(password, hashes.getFirst())) return Optional.empty();
        return Optional.of(userId);
    }

    @Override
    public List<InboxMessage> inbox(String userId, int limit) {
        return jdbc.query("""
                SELECT notice_id, content, visible_at FROM d_in_app_inbox
                WHERE recipient_id = ? ORDER BY visible_at DESC, notice_id DESC LIMIT ?
                """, (rs, i) -> new InboxMessage(rs.getLong(1), rs.getString(2),
                rs.getTimestamp(3).toInstant()), userId, Math.max(1, Math.min(limit, 200)));
    }

    private static String share() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? " FOR SHARE" : "";
    }

    private static Room room(ResultSet rs, int row) throws SQLException {
        return new Room(rs.getString("room_id"), rs.getString("code"), rs.getString("name"),
                rs.getString("department"), "ACTIVE".equals(rs.getString("status")),
                rs.getObject("opens_at", LocalTime.class), rs.getObject("closes_at", LocalTime.class));
    }

    private static Seat seat(ResultSet rs, int row) throws SQLException {
        return new Seat(rs.getString("room_id"), rs.getString("seat_id"), rs.getString("code"),
                rs.getBoolean("power_outlet"), "ACTIVE".equals(rs.getString("status")));
    }
}
