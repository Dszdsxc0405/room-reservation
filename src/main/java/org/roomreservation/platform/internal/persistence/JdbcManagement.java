package org.roomreservation.platform.internal.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import org.roomreservation.platform.Management;
import org.roomreservation.platform.PlatformFacts.*;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
@Lazy
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcManagement implements Management {
    private final JdbcTemplate jdbc;
    private final JdbcPlatformFacts facts;
    private final ObjectMapper json;

    public JdbcManagement(JdbcTemplate jdbc, JdbcPlatformFacts facts, ObjectMapper json) {
        this.jdbc = jdbc;
        this.facts = facts;
        this.json = json;
    }

    private boolean system(String actor) {
        var account = facts.actor(actor).orElseThrow(SecurityException::new);
        if (account.has(Role.SYSTEM_ADMIN)) return true;
        if (!account.has(Role.ROOM_ADMIN)) throw new SecurityException("需要管理权限");
        return false;
    }

    @Override
    public Snapshot read(String actor, Instant now) {
        boolean system = system(actor);
        var rooms = facts.rooms().stream()
                .filter(r -> system || facts.hasRoomGrant(actor, r.roomId(), Role.ROOM_ADMIN))
                .map(r -> facts.schedule(r, now)).toList();
        var seats = rooms.stream().flatMap(r -> facts.seatsAt(r.roomId(), now).stream()).toList();
        var staff = system ? jdbc.queryForList(
                "SELECT user_id FROM d_user WHERE active AND kind='STAFF' ORDER BY user_id", String.class)
                .stream().map(id -> facts.actor(id).orElseThrow()).toList() : List.<Actor>of();
        var grants = system ? jdbc.query("SELECT * FROM d_room_grant ORDER BY room_id,user_id,role",
                (rs, i) -> new Grant(rs.getString("room_id"), rs.getString("user_id"),
                        Role.valueOf(rs.getString("role")))) : List.<Grant>of();
        var plans = rooms.stream().flatMap(room -> jdbc.query("""
                SELECT * FROM d_management_plan WHERE room_id=? AND cancelled_at IS NULL
                AND effective_at > ? ORDER BY effective_at,sequence_no
                """, JdbcPlatformFacts::plan, room.roomId(), Timestamp.from(now)).stream()).toList();
        return new Snapshot(rooms, seats, facts.policy(), staff, grants, plans, system,
                rooms.stream().filter(r -> !r.active() && (facts.retired(r.roomId(), null, now)
                        || !facts.room(r.roomId()).orElseThrow().active())).map(Room::roomId).toList(),
                seats.stream().filter(s -> !s.active() && (facts.retired(s.roomId(), s.seatId(), now)
                        || !facts.seat(s.roomId(), s.seatId()).orElseThrow().active())).map(Seat::code).toList());
    }

    @Override
    public Plan save(String actor, Command c, Instant now) {
        if (c.operationId() == null || c.action() == null) throw new IllegalArgumentException("缺少操作编号或类型");
        // Serialize administrator writes, including simultaneous revocation of different managers.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(71249302)");
        boolean system = system(actor);
        String id = c.operationId().toString();
        String payload = json.writeValueAsString(c);
        int inserted = jdbc.update("""
                INSERT INTO d_management_operation VALUES (?,?,?,?) ON CONFLICT DO NOTHING
                """, id, actor, payload, Timestamp.from(now));
        if (inserted == 0) {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT actor_id=? AND payload=? FROM d_management_operation WHERE operation_id=?
                    """, Boolean.class, actor, payload, id))) throw new IllegalStateException("操作编号已用于其他请求");
            return null;
        }
        boolean global = switch (c.action()) {
            case LIMITS, CREATE_ROOM, GRANT_ROLE, REVOKE_ROLE, GRANT_ROOM, REVOKE_ROOM -> true;
            default -> false;
        };
        if (!system && (global || !facts.hasRoomGrant(actor, required(c.roomId()), Role.ROOM_ADMIN))) {
            throw new SecurityException("无此操作权限");
        }
        if (!global) {
            var status = jdbc.queryForList("SELECT status FROM d_room WHERE room_id=? FOR UPDATE",
                    String.class, required(c.roomId()));
            if (status.isEmpty()) throw new NoSuchElementException("教室不存在");
            if ("RETIRED".equals(status.getFirst()) || facts.retired(c.roomId(), null, now)) throw new IllegalStateException("教室已注销");
        }
        Plan plan = null;
        switch (c.action()) {
            case CREATE_ROOM -> {
                hours(c);
                if (actor.equals(c.userId())) throw new SecurityException("不能给自己新增权限");
                requireRole(c.userId(), Role.ROOM_ADMIN);
                jdbc.update("""
                    INSERT INTO d_room(room_id,code,name,department,opens_at,closes_at) VALUES (?,?,?,?,?,?)
                    """, required(c.roomId()), required(c.code()), required(c.name()), department(c),
                        c.opensAt(), c.closesAt());
                jdbc.update("INSERT INTO d_room_grant VALUES (?,?,'ROOM_ADMIN')", c.userId(), c.roomId());
            }
            case UPDATE_ROOM -> jdbc.update("UPDATE d_room SET code=?,name=?,department=? WHERE room_id=?",
                    required(c.code()), required(c.name()), department(c), c.roomId());
            case CREATE_SEAT, UPDATE_SEAT -> {
                if (c.powerOutlet() == null) throw new IllegalArgumentException("缺少插座标记");
                String seat = required(c.seatId());
                if (c.action() == Action.CREATE_SEAT) {
                    jdbc.update("INSERT INTO d_seat(room_id,seat_id,code,power_outlet) VALUES (?,?,?,?)",
                            c.roomId(), seat, required(c.code()), c.powerOutlet());
                } else {
                    requireSeat(c, now);
                    jdbc.update("UPDATE d_seat SET code=?,power_outlet=? WHERE room_id=? AND seat_id=?",
                            required(c.code()), c.powerOutlet(), c.roomId(), seat);
                }
            }
            case LIMITS -> {
                if (c.personalMaxHours() == null || c.roomMaxHours() == null
                        || c.personalMaxHours() < 1 || c.roomMaxHours() < 1) {
                    throw new IllegalArgumentException("时长上限必须为正整数");
                }
                jdbc.update("UPDATE d_school_policy SET personal_max_hours=?,room_max_hours=?,revision=revision+1 WHERE id=1",
                        c.personalMaxHours(), c.roomMaxHours());
            }
            case GRANT_ROLE, REVOKE_ROLE, GRANT_ROOM, REVOKE_ROOM -> permissions(actor, c, now);
            case CANCEL_PLAN -> {
                plan = jdbc.query("""
                        UPDATE d_management_plan SET cancelled_at=? WHERE id=? AND room_id=?
                        AND effective_at>? AND cancelled_at IS NULL RETURNING *
                        """, JdbcPlatformFacts::plan, Timestamp.from(now), required(c.planId()), c.roomId(),
                        Timestamp.from(now)).stream().findFirst().orElseThrow(() -> new IllegalStateException("计划已生效、已撤销或不存在"));
            }
            case CLOSE, HOURS, RESTORE, RETIRE_ROOM, SUSPEND_SEAT, RESTORE_SEAT, RETIRE_SEAT -> {
                Instant at = c.effectiveAt() == null ? now : c.effectiveAt().truncatedTo(ChronoUnit.MICROS);
                if (at.isBefore(now)) throw new IllegalArgumentException("生效时间不能早于当前时间");
                boolean hours = c.action() == Action.HOURS;
                if (hours) hours(c);
                boolean seat = switch (c.action()) {
                    case RETIRE_SEAT, SUSPEND_SEAT, RESTORE_SEAT -> true;
                    default -> false;
                };
                if (seat) requireSeat(c, now);
                // Retirement is terminal. Resolve conflicting future plans explicitly before saving.
                if (facts.retired(c.roomId(), null, at) || (seat && facts.retired(c.roomId(), c.seatId(), at))) {
                    throw new IllegalStateException("该时点教室或座位已注销");
                }
                if ((c.action() == Action.RETIRE_ROOM || c.action() == Action.RETIRE_SEAT)
                        && jdbc.queryForObject("""
                            SELECT EXISTS(SELECT FROM d_management_plan WHERE room_id=?
                                AND (CAST(? AS text) IS NULL OR seat_id=?) AND effective_at>?
                                AND cancelled_at IS NULL)
                            """, Boolean.class, c.roomId(), seat ? c.seatId() : null, c.seatId(), Timestamp.from(at))) {
                    throw new IllegalStateException("请先撤销注销时点之后的计划");
                }
                plan = jdbc.queryForObject("""
                        INSERT INTO d_management_plan(id,room_id,seat_id,kind,effective_at,opens_at,closes_at)
                        VALUES (?,?,?,?,?,?,?) RETURNING *
                        """, JdbcPlatformFacts::plan, id, c.roomId(), seat ? c.seatId() : null,
                        c.action().name(), Timestamp.from(at), hours ? c.opensAt() : null, hours ? c.closesAt() : null);
            }
        }
        if (plan != null && plan.seatId() == null) requireCoverage(plan.roomId(), now);
        facts.record("D", "MANAGEMENT", id, c.action().name(), actor, now);
        return plan;
    }

    private void requireSeat(Command c, Instant at) {
        if (facts.seat(c.roomId(), required(c.seatId())).filter(Seat::active).isEmpty()
                || facts.retired(c.roomId(), c.seatId(), at)) {
            throw new NoSuchElementException("座位不存在或已注销");
        }
    }

    private void requireRole(String user, Role role) {
        if (facts.actor(required(user)).filter(a -> a.kind() == UserKind.STAFF && a.has(role)).isEmpty()) {
            throw new IllegalArgumentException("请先授予对应角色");
        }
    }

    private void permissions(String actor, Command c, Instant now) {
        String user = required(c.userId());
        if (c.role() == null || facts.actor(user).filter(a -> a.kind() == UserKind.STAFF).isEmpty()) {
            throw new IllegalArgumentException("请选择有效的教职工和角色");
        }
        boolean grant = c.action() == Action.GRANT_ROLE || c.action() == Action.GRANT_ROOM;
        if (grant && actor.equals(user)) throw new SecurityException("不能给自己新增权限");
        String role = c.role().name();
        var affected = c.role() == Role.ROOM_ADMIN && !grant ? jdbc.queryForList("""
                SELECT room_id FROM d_room_grant WHERE user_id=? AND role='ROOM_ADMIN'
                AND (CAST(? AS text) IS NULL OR room_id=?)
                """, String.class, user, c.action() == Action.REVOKE_ROLE ? null : c.roomId(), c.roomId())
                : List.<String>of();
        if (c.action() == Action.GRANT_ROLE) {
            jdbc.update("INSERT INTO d_user_role VALUES (?,?) ON CONFLICT DO NOTHING", user, role);
        } else if (c.action() == Action.REVOKE_ROLE) {
            jdbc.update("DELETE FROM d_room_grant WHERE user_id=? AND role=?", user, role);
            jdbc.update("DELETE FROM d_user_role WHERE user_id=? AND role=?", user, role);
        } else {
            if (c.role() == Role.SYSTEM_ADMIN) throw new IllegalArgumentException("系统管理员不按教室授权");
            requireRole(user, c.role());
            String room = required(c.roomId());
            facts.room(room).orElseThrow(NoSuchElementException::new);
            if (grant) jdbc.update("INSERT INTO d_room_grant VALUES (?,?,?) ON CONFLICT DO NOTHING", user, room, role);
            else jdbc.update("DELETE FROM d_room_grant WHERE user_id=? AND room_id=? AND role=?", user, room, role);
        }
        for (String room : affected) requireCoverage(room, now);
    }

    private void requireCoverage(String roomId, Instant now) {
        if (jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM d_room_grant g JOIN d_user_role u USING(user_id,role)
                    JOIN d_user a USING(user_id) WHERE g.room_id=? AND g.role='ROOM_ADMIN' AND a.active)
                """, Boolean.class, roomId)) return;
        var room = facts.room(roomId).orElseThrow();
        boolean reopening = jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM d_management_plan WHERE room_id=? AND cancelled_at IS NULL
                    AND kind='RESTORE' AND effective_at>?)
                """, Boolean.class, roomId, Timestamp.from(now));
        if (facts.schedule(room, now).active() || reopening) {
            throw new IllegalStateException("请先为教室补充管理员");
        }
    }

    private static void hours(Command c) {
        if (c.opensAt() == null || c.closesAt() == null || !c.opensAt().isBefore(c.closesAt())) {
            throw new IllegalArgumentException("请填写有效开放时间");
        }
    }

    private static String department(Command c) {
        return c.department() == null || c.department().isBlank() ? null : c.department().strip();
    }

    private static String required(String value) {
        if (value == null || value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException("必填项为空或含首尾空格");
        }
        return value;
    }
}
