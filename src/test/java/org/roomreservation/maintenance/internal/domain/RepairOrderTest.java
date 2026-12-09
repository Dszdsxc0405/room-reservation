package org.roomreservation.maintenance.internal.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RepairOrderTest {
    private static final Instant REPORTED_AT = Instant.parse("2026-12-08T01:00:00Z");
    private static final UUID ORDER_ID = UUID.fromString("c179b190-6bbf-43a6-9134-eedbff6b08fe");

    @Test
    void distinguishesRoomAndSeatReportsInTheSameRoom() {
        var room = new RepairOrder.Resource("room-1", null);
        var seat = new RepairOrder.Resource("room-1", "A01");

        assertEquals(RepairOrder.ResourceType.ROOM, report(room).resource().type());
        assertEquals(RepairOrder.ResourceType.SEAT, report(seat).resource().type());
        assertNotEquals(room, seat);
    }

    @Test
    void assignmentKeepsReportAndRecordsActorsAndTime() {
        var order = report(new RepairOrder.Resource("room-1", "A01"));
        var assignment = new RepairOrder.Assignment("admin", "technician", REPORTED_AT.plusSeconds(60));
        var assigned = order.assign(assignment);

        assertEquals(RepairOrder.State.REPORTED, order.state());
        assertEquals(RepairOrder.State.ASSIGNED, assigned.state());
        assertEquals(assignment, assigned.assignment());
        assertEquals(ORDER_ID, assigned.id());
        assertEquals(order.resource(), assigned.resource());
        assertEquals("reporter", assigned.reporterId());
        assertEquals("插座损坏", assigned.description());
        assertEquals(REPORTED_AT, assigned.reportedAt());
    }

    @Test
    void initialAssignmentCannotOverwriteAnotherAssignment() {
        var order = report(new RepairOrder.Resource("room-1", null))
                .assign(new RepairOrder.Assignment("admin", "technician", REPORTED_AT));

        assertThrows(IllegalStateException.class, () -> order.assign(
                new RepairOrder.Assignment("admin", "other-technician", REPORTED_AT.plusSeconds(1))));
    }

    @Test
    void repairWaitsUntilProtectedUseEndsAndRequiresAssignedTechnician() {
        var assigned = assigned();
        var end = REPORTED_AT.plusSeconds(60);
        assertThrows(IllegalStateException.class, () -> assigned.start("technician", end.minusNanos(1), end));
        assertThrows(IllegalStateException.class, () -> assigned.start("outsider", end, end));
        assertEquals(RepairOrder.State.REPAIRING, assigned.start("technician", end, end).state());
    }

    @Test
    void escalationStartsAt72HoursAndReworkStartsANewRound() {
        var active = assigned().start("technician", REPORTED_AT, null);
        var deadline = REPORTED_AT.plusSeconds(72 * 3600);
        assertFalse(active.escalateIfDue(deadline.minusNanos(1)).escalated());
        var escalated = active.escalateIfDue(deadline);
        assertTrue(escalated.escalated());
        assertEquals(escalated, escalated.escalateIfDue(deadline.plusSeconds(1)));
        var rework = escalated.complete("technician").inspect(false);
        assertTrue(rework.active());
        var assignedAgain = rework.assign(new RepairOrder.Assignment("admin", "new-tech", deadline));
        assertThrows(IllegalStateException.class, () -> assignedAgain.cancel("reporter"));
        var restarted = assignedAgain.start("new-tech", deadline, null);
        assertEquals(2, restarted.round());
        assertFalse(restarted.escalateIfDue(deadline).escalated());
        assertTrue(restarted.escalateIfDue(deadline.plusSeconds(72 * 3600)).escalated());
    }

    @Test
    void cancellationAndEvaluationBelongToReporterAtDifferentStages() {
        var assigned = assigned();
        assertThrows(IllegalStateException.class, () -> assigned.cancel("outsider"));
        assertFalse(assigned.cancel("reporter").active());
        var completed = assigned.start("technician", REPORTED_AT, null).complete("technician");
        assertThrows(IllegalStateException.class, () -> completed.requireReporterForEvaluation("reporter"));
        var accepted = completed.inspect(true);
        assertFalse(accepted.active());
        assertThrows(IllegalStateException.class, () -> accepted.requireReporterForEvaluation("outsider"));
        accepted.requireReporterForEvaluation("reporter");
    }

    private static RepairOrder assigned() {
        return report(new RepairOrder.Resource("room-1", null))
                .assign(new RepairOrder.Assignment("admin", "technician", REPORTED_AT));
    }

    private static RepairOrder report(RepairOrder.Resource resource) {
        return RepairOrder.report(ORDER_ID, resource, "reporter", "插座损坏", REPORTED_AT);
    }
}
