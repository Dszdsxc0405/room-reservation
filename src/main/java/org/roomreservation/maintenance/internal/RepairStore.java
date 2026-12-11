package org.roomreservation.maintenance.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.roomreservation.maintenance.MaintenancePort.Event;
import org.roomreservation.maintenance.MaintenancePort.Restrictions;
import org.roomreservation.maintenance.internal.domain.RepairOrder;
import org.roomreservation.maintenance.internal.domain.RepairOrder.Assignment;
import org.roomreservation.maintenance.internal.domain.RepairOrder.Resource;
import org.roomreservation.maintenance.internal.domain.RepairOrder.State;
import org.springframework.jdbc.core.JdbcTemplate;

final class RepairStore {
    private final JdbcTemplate jdbc;

    RepairStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    Optional<RepairOrder> find(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM m3_repair_order WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> {
                    String technician = rs.getString("technician_id");
                    var assigned = technician == null ? null : new Assignment(rs.getString("administrator_id"),
                            technician, rs.getObject("assigned_at", OffsetDateTime.class).toInstant());
                    var started = rs.getObject("started_at", OffsetDateTime.class);
                    return RepairOrder.restore(id, new Resource(rs.getString("room_id"), rs.getString("seat_id")),
                            rs.getString("reporter_id"), rs.getString("description"),
                            rs.getObject("reported_at", OffsetDateTime.class).toInstant(), assigned,
                            State.valueOf(rs.getString("state")), started == null ? null : started.toInstant(),
                            rs.getInt("round"), rs.getBoolean("escalated"));
                }, id).stream().findFirst();
    }

    List<UUID> idsInRoom(String roomId) {
        return jdbc.queryForList("""
                SELECT id FROM m3_repair_order WHERE room_id = ? ORDER BY reported_at DESC, id
                """, UUID.class, roomId);
    }

    boolean insert(RepairOrder order) {
        return jdbc.update("""
                INSERT INTO m3_repair_order (id, room_id, seat_id, reporter_id, description, reported_at, state)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, order.id(), order.resource().roomId(), order.resource().seatId(), order.reporterId(),
                order.description(), timestamp(order.reportedAt()), order.state().name()) == 1;
    }

    void update(RepairOrder order) {
        var assignment = order.assignment();
        jdbc.update("""
                UPDATE m3_repair_order SET state = ?, administrator_id = ?, technician_id = ?,
                    assigned_at = ?, started_at = ?, round = ?, escalated = ? WHERE id = ?
                """, order.state().name(), assignment == null ? null : assignment.administratorId(),
                assignment == null ? null : assignment.technicianId(),
                assignment == null ? null : timestamp(assignment.assignedAt()), timestamp(order.startedAt()),
                order.round(), order.escalated(), order.id());
    }

    void append(UUID id, Event event) {
        jdbc.update("""
                INSERT INTO m3_repair_history (order_id, action, actor_id, detail, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, event.action(), event.actor(), event.detail(), timestamp(event.at()));
    }

    List<Event> history(UUID id) {
        return jdbc.query("""
                SELECT action, actor_id, detail, occurred_at FROM m3_repair_history WHERE order_id = ? ORDER BY id
                """, (rs, row) -> new Event(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getObject(4, OffsetDateTime.class).toInstant()), id);
    }

    Restrictions restrictions(String roomId) {
        List<String> seats = jdbc.query("""
                SELECT seat_id FROM m3_repair_order WHERE room_id = ? AND state NOT IN ('ACCEPTED','CANCELLED')
                ORDER BY seat_id
                """, (rs, row) -> rs.getString(1), roomId);
        return new Restrictions(seats.contains(null), seats.stream().filter(java.util.Objects::nonNull).toList());
    }

    List<UUID> due(Instant cutoff) {
        return jdbc.query("""
                SELECT id FROM m3_repair_order WHERE state = 'REPAIRING' AND NOT escalated AND started_at <= ?
                ORDER BY started_at, id
                """, (rs, row) -> rs.getObject(1, UUID.class), timestamp(cutoff));
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
