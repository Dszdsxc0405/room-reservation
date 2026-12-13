package org.roomreservation.roomapplication.internal;

import static org.roomreservation.roomapplication.RoomApplications.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

final class ApplicationStore {
    private final JdbcTemplate jdbc;

    ApplicationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Application> find(UUID id) {
        return jdbc.query("SELECT * FROM m2_application WHERE id = ?",
                ApplicationStore::map, id).stream().findFirst();
    }

    List<Application> forApplicant(String applicant) {
        return jdbc.query("""
                SELECT * FROM m2_application WHERE applicant = ? ORDER BY created_at DESC, id
                """, ApplicationStore::map, applicant);
    }

    boolean insert(Application app, Instant now) {
        return jdbc.update("""
                INSERT INTO m2_application
                    (id, applicant, room_id, starts_at, ends_at, purpose, created_at, state, deadline)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING
                """, app.id(), app.applicant(), app.slot().roomId(), time(app.slot().start()),
                time(app.slot().end()), app.purpose(), time(now), app.state().name(), time(app.deadline())) == 1;
    }

    void transition(Application app, State next, String actor, String reason,
                    Instant now, Instant deadline, UUID invalidationId) {
        jdbc.update("UPDATE m2_application SET state = ?, deadline = ?, reason = ? WHERE id = ?",
                next.name(), time(deadline), reason, app.id());
        jdbc.update("""
                INSERT INTO m2_application_event
                    (application_id, previous_state, next_state, actor, reason, occurred_at, invalidation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, app.id(), app.state().name(), next.name(), actor, reason, time(now), invalidationId);
    }

    boolean reviewed(UUID id, State stage, String actor, boolean approve) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM m2_application_event
                 WHERE application_id = ? AND previous_state = ? AND actor = ?
                   AND (reason = ? OR (? AND reason = 'APPROVAL_OVERLAP')))
                """, Boolean.class, id, stage.name(), actor, approve ? "REVIEW_APPROVED" : "REVIEW_REJECTED",
                approve));
    }

    List<Application> pending(String roomId, State stage, Instant now) {
        return jdbc.query("""
                SELECT * FROM m2_application WHERE room_id = ? AND state = ? AND deadline > ?
                ORDER BY deadline, id
                """, ApplicationStore::map, roomId, stage.name(), time(now));
    }

    boolean overlapsApproval(Slot slot) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM m2_application WHERE room_id = ? AND state = 'APPROVED'
                  AND starts_at < ? AND ends_at > ?)
                """, Boolean.class, slot.roomId(), time(slot.end()), time(slot.start())));
    }

    List<Application> affected(Slot slot, Instant now) {
        return jdbc.query("""
                SELECT * FROM m2_application WHERE room_id = ?
                  AND starts_at < ? AND ends_at > ?
                  AND (state IN ('ROOM_REVIEW', 'SYSTEM_REVIEW') OR (state = 'APPROVED' AND starts_at > ?))
                ORDER BY id FOR UPDATE
                """, ApplicationStore::map, slot.roomId(), time(slot.end()), time(slot.start()), time(now));
    }

    boolean beginManagementChange(UUID id, String roomId, Instant effectiveAt, String actor, String reason) {
        int inserted = jdbc.update("""
                INSERT INTO m2_invalidation (operation_id, room_id, starts_at, ends_at, reason, actor)
                VALUES (?, ?, ?, 'infinity', ?, ?) ON CONFLICT DO NOTHING
                """, id, roomId, time(effectiveAt), reason, actor);
        if (inserted == 1) return true;
        boolean matches = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT room_id = ? AND starts_at = ? AND ends_at = 'infinity' AND reason = ? AND actor = ?
                FROM m2_invalidation WHERE operation_id = ?
                """, Boolean.class, roomId, time(effectiveAt), reason, actor, id));
        if (!matches) throw new IllegalArgumentException("Plan ID already used with a different command");
        return false;
    }

    List<Application> managementCandidates(String roomId, Instant effectiveAt, Instant now, boolean seatOnly) {
        return jdbc.query("""
                SELECT * FROM m2_application WHERE room_id = ? AND ends_at > ? AND ends_at > ?
                  AND state IN ('ROOM_REVIEW', 'SYSTEM_REVIEW', 'APPROVED')
                  AND (starts_at > ? OR (? AND state = 'APPROVED'))
                ORDER BY id FOR UPDATE
                """, ApplicationStore::map, roomId, time(effectiveAt), time(now), time(now), seatOnly);
    }

    boolean beginInvalidation(Invalidation command) {
        var slot = command.affected();
        return jdbc.update("""
                INSERT INTO m2_invalidation (operation_id, room_id, starts_at, ends_at, reason, actor)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, command.operationId(), slot.roomId(), time(slot.start()), time(slot.end()),
                command.reason().name(), command.actor()) == 1;
    }

    List<UUID> invalidationResult(Invalidation command) {
        var slot = command.affected();
        boolean matches = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM m2_invalidation WHERE operation_id = ? AND room_id = ?
                  AND starts_at = ? AND ends_at = ? AND reason = ? AND actor = ?)
                """, Boolean.class, command.operationId(), slot.roomId(), time(slot.start()),
                time(slot.end()), command.reason().name(), command.actor()));
        if (!matches) throw new IllegalArgumentException("Invalidation ID already used with a different command");
        return jdbc.queryForList("""
                SELECT application_id FROM m2_application_event WHERE invalidation_id = ? ORDER BY application_id
                """, UUID.class, command.operationId());
    }

    List<UUID> due(Instant now) {
        return jdbc.queryForList("""
                SELECT id FROM m2_application WHERE deadline <= ? ORDER BY deadline, id LIMIT 100
                """, UUID.class, time(now));
    }

    Optional<Instant> activeUntil(String roomId, Instant now) {
        Timestamp end = jdbc.queryForObject("""
                SELECT max(ends_at) FROM m2_application
                WHERE room_id = ? AND state = 'APPROVED' AND starts_at <= ? AND ends_at > ?
                """, Timestamp.class, roomId, time(now), time(now));
        return Optional.ofNullable(end).map(Timestamp::toInstant);
    }

    private static Application map(ResultSet rs, int row) throws SQLException {
        var slot = new Slot(rs.getString("room_id"), rs.getTimestamp("starts_at").toInstant(),
                rs.getTimestamp("ends_at").toInstant());
        var deadline = rs.getTimestamp("deadline");
        return new Application(rs.getObject("id", UUID.class), rs.getString("applicant"), slot,
                rs.getString("purpose"), State.valueOf(rs.getString("state")),
                deadline == null ? null : deadline.toInstant(), rs.getString("reason"), List.of());
    }

    private static Timestamp time(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }
}
