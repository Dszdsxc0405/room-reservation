package org.roomreservation.maintenance.internal.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** M3 工单的首轮领域状态。权限和跨模块提交由应用层负责。 */
public final class RepairOrder {
    public enum State { REPORTED, ASSIGNED, REPAIRING, AWAITING_ACCEPTANCE, REWORK_REQUIRED, ACCEPTED, CANCELLED }
    public enum ResourceType { ROOM, SEAT }

    public record Resource(String roomId, String seatId) {
        public Resource {
            requireText(roomId, "roomId");
            if (seatId != null) {
                requireText(seatId, "seatId");
            }
        }

        public ResourceType type() {
            return seatId == null ? ResourceType.ROOM : ResourceType.SEAT;
        }
    }

    public record Assignment(String administratorId, String technicianId, Instant assignedAt) {
        public Assignment {
            requireText(administratorId, "administratorId");
            requireText(technicianId, "technicianId");
            Objects.requireNonNull(assignedAt, "assignedAt");
        }
    }

    private final UUID id;
    private final Resource resource;
    private final String reporterId;
    private final String description;
    private final Instant reportedAt;
    private final Assignment assignment;
    private final State state;
    private final Instant startedAt;
    private final int round;
    private final boolean escalated;

    private RepairOrder(UUID id, Resource resource, String reporterId, String description,
                        Instant reportedAt, Assignment assignment, State state, Instant startedAt,
                        int round, boolean escalated) {
        this.id = id;
        this.resource = resource;
        this.reporterId = reporterId;
        this.description = description;
        this.reportedAt = reportedAt;
        this.assignment = assignment;
        this.state = state;
        this.startedAt = startedAt;
        this.round = round;
        this.escalated = escalated;
    }

    public static RepairOrder report(UUID id, Resource resource, String reporterId,
                                     String description, Instant reportedAt) {
        return new RepairOrder(Objects.requireNonNull(id, "id"),
                Objects.requireNonNull(resource, "resource"),
                requireText(reporterId, "reporterId"), requireText(description, "description"),
                Objects.requireNonNull(reportedAt, "reportedAt"), null, State.REPORTED, null, 0, false);
    }

    public RepairOrder assign(Assignment next) {
        Objects.requireNonNull(next, "assignment");
        requireState(State.REPORTED, State.REWORK_REQUIRED);
        if (next.assignedAt().isBefore(startedAt == null ? reportedAt : startedAt)) {
            throw new IllegalArgumentException("派单时间早于报修时间");
        }
        return change(State.ASSIGNED, next, startedAt, round, escalated);
    }

    public RepairOrder start(String technicianId, Instant at, Instant protectedUseEnd) {
        requireState(State.ASSIGNED);
        requireTechnician(technicianId);
        if (at.isBefore(assignment.assignedAt()) || (protectedUseEnd != null && at.isBefore(protectedUseEnd))) {
            throw new IllegalStateException("当前仍不能开始维修");
        }
        return change(State.REPAIRING, assignment, at, round + 1, false);
    }

    public RepairOrder complete(String technicianId) {
        requireState(State.REPAIRING);
        requireTechnician(technicianId);
        return change(State.AWAITING_ACCEPTANCE, assignment, startedAt, round, escalated);
    }

    public RepairOrder inspect(boolean passed) {
        requireState(State.AWAITING_ACCEPTANCE);
        return change(passed ? State.ACCEPTED : State.REWORK_REQUIRED, assignment, startedAt, round, escalated);
    }

    public RepairOrder cancel(String actorId) {
        requireState(State.REPORTED, State.ASSIGNED);
        if (round != 0 || !reporterId.equals(actorId)) {
            throw new IllegalStateException("仅原报修人可在首次维修开始前撤单");
        }
        return change(State.CANCELLED, assignment, startedAt, round, escalated);
    }

    public RepairOrder escalateIfDue(Instant at) {
        if (state != State.REPAIRING || escalated || at.isBefore(startedAt.plus(Duration.ofHours(72)))) {
            return this;
        }
        return change(state, assignment, startedAt, round, true);
    }

    public boolean active() {
        return state != State.ACCEPTED && state != State.CANCELLED;
    }

    public void requireReporterForEvaluation(String actorId) {
        requireState(State.ACCEPTED);
        if (!reporterId.equals(actorId)) {
            throw new IllegalStateException("仅原报修人可评价");
        }
    }

    private void requireTechnician(String actorId) {
        if (!assignment.technicianId().equals(actorId)) {
            throw new IllegalStateException("仅当前维修员可处理");
        }
    }

    private void requireState(State... allowed) {
        for (State candidate : allowed) {
            if (state == candidate) return;
        }
        throw new IllegalStateException("当前工单状态不允许该操作");
    }

    private RepairOrder change(State next, Assignment nextAssignment, Instant nextStart, int nextRound,
                               boolean nextEscalated) {
        return new RepairOrder(id, resource, reporterId, description, reportedAt, nextAssignment,
                next, nextStart, nextRound, nextEscalated);
    }

    public static RepairOrder restore(UUID id, Resource resource, String reporter, String description,
                                      Instant reportedAt, Assignment assignment, State state,
                                      Instant startedAt, int round, boolean escalated) {
        return new RepairOrder(id, resource, reporter, description, reportedAt, assignment,
                state, startedAt, round, escalated);
    }

    public UUID id() { return id; }
    public Resource resource() { return resource; }
    public String reporterId() { return reporterId; }
    public String description() { return description; }
    public Instant reportedAt() { return reportedAt; }
    public Assignment assignment() { return assignment; }
    public State state() { return state; }
    public Instant startedAt() { return startedAt; }
    public int round() { return round; }
    public boolean escalated() { return escalated; }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
