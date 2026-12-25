package org.roomreservation.workflow;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.BiPredicate;
import org.roomreservation.platform.Management;
import org.roomreservation.platform.Management.Action;
import org.roomreservation.platform.Management.Command;
import org.roomreservation.platform.Management.Snapshot;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Lazy
public class ManagementWorkflow {
    private final Management management;
    private final PlatformFacts facts;
    private final SeatRestrictionPort seats;
    private final RoomApplications applications;
    private final Clock clock;

    public ManagementWorkflow(Management management, PlatformFacts facts, SeatRestrictionPort seats,
                              RoomApplications applications, ObjectProvider<Clock> clocks) {
        this.management = management;
        this.facts = facts;
        this.seats = seats;
        this.applications = applications;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public Snapshot read(String actor) {
        return management.read(actor, clock.instant());
    }

    @Transactional
    public Snapshot execute(String actor, Command command) {
        if (command.action() == null) throw new IllegalArgumentException("请选择操作");
        switch (command.action()) {
            case CLOSE, HOURS, RESTORE, RETIRE_ROOM, SUSPEND_SEAT, RESTORE_SEAT, RETIRE_SEAT, CANCEL_PLAN, CREATE_SEAT, UPDATE_SEAT, UPDATE_ROOM ->
                    seats.lock(new SeatRestrictionPort.Target(command.roomId(), null));
            default -> { }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var plan = management.save(actor, command, now);
        if (plan != null) {
            boolean withdrawing = command.action() == Action.CANCEL_PLAN;
            boolean restoring = plan.kind() == Action.RESTORE || plan.kind() == Action.RESTORE_SEAT;
            if (withdrawing && !restoring) {
                seats.releaseManagementChange(plan.id(), plan.roomId(), plan.seatId(), now);
            }
            // Cancelling a future restoration or extension may itself narrow availability.
            boolean narrows = withdrawing ? restoring : !restoring;
            if (plan.kind() == Action.HOURS || narrows) {
                boolean temporarySeat = plan.kind() == Action.SUSPEND_SEAT || plan.kind() == Action.RESTORE_SEAT;
                BiPredicate<Instant, Instant> conflicts = plan.seatId() == null
                        ? (start, end) -> !facts.isOpen(plan.roomId(), start, end)
                        : (start, end) -> !facts.seatAvailable(plan.roomId(), plan.seatId(), start, end);
                String op = command.operationId().toString();
                boolean roomClosure = plan.kind() == Action.CLOSE || plan.kind() == Action.RETIRE_ROOM
                        || (withdrawing && plan.kind() == Action.RESTORE);
                seats.applyManagementChange(op, plan.roomId(), plan.seatId(), plan.effectiveAt(), now, actor,
                        temporarySeat, roomClosure, conflicts);
                applications.applyManagementChange(op, plan.roomId(), plan.seatId(), plan.effectiveAt(), now, actor,
                        temporarySeat, conflicts);
            }
        }
        return management.read(actor, now);
    }
}
