package org.roomreservation.workflow;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.roomreservation.maintenance.MaintenanceDependencies;
import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.maintenance.MaintenancePort.Action;
import org.roomreservation.maintenance.MaintenancePort.Resource;
import org.roomreservation.maintenance.MaintenancePort.SeatRef;
import org.roomreservation.platform.AuditPort;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.ResourceFactsPort;
import org.roomreservation.platform.ResourceFactsPort.Role;
import org.roomreservation.roomapplication.RoomApplicationDependencies;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.SeatRestrictionPort.Apply;
import org.roomreservation.seatbooking.SeatRestrictionPort.Source;
import org.roomreservation.seatbooking.SeatRestrictionPort.SourceType;
import org.roomreservation.seatbooking.SeatRestrictionPort.Target;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("web-demo")
class WebDemoWorkflow {
    private static final Instant END_OF_DEMO_RANGE = Instant.parse("9999-12-31T00:00:00Z");

    @Bean
    RoomApplicationDependencies.Policy webApplicationPolicy(ResourceFactsPort facts, PlatformFacts platform) {
        return new RoomApplicationDependencies.Policy() {
            @Override
            public RoomApplicationDependencies.Eligibility eligibility(String id, RoomApplications.Slot slot) {
                var actor = platform.actor(id).orElseThrow(() -> new SecurityException("账号不可用"));
                var kind = switch (actor.kind()) {
                    case STUDENT -> RoomApplicationDependencies.ApplicantKind.STUDENT;
                    case STAFF -> RoomApplicationDependencies.ApplicantKind.STAFF;
                };
                var room = facts.room(slot.roomId());
                return new RoomApplicationDependencies.Eligibility(kind, actor.department(), room.isPresent(),
                        room.map(ResourceFactsPort.Room::department).orElse(null),
                        facts.open(slot.roomId(), slot.start(), slot.end()), facts.roomMaxHours(),
                        platform.seats(slot.roomId()).stream()
                                .filter(seat -> !platform.seatAvailable(slot.roomId(), seat.seatId(), slot.start(), slot.end()))
                                .map(PlatformFacts.Seat::seatId).toList());
            }

            @Override
            public boolean canReview(String reviewer, String room, State stage) {
                return facts.room(room).isPresent() && switch (stage) {
                    case ROOM_REVIEW -> facts.canManageRoom(reviewer, room);
                    case SYSTEM_REVIEW -> hasRole(facts, reviewer, Role.SYSTEM_ADMIN);
                    default -> false;
                };
            }
        };
    }

    @Bean
    RoomApplicationDependencies.Repairs webApplicationRepairs(ObjectProvider<MaintenancePort> repairs) {
        return slot -> {
            var restrictions = repairs.getObject().restrictions(slot.roomId());
            return new RoomApplicationDependencies.RepairStatus(
                    restrictions.roomBlocked(), restrictions.unavailableSeats());
        };
    }

    @Bean
    RoomApplicationDependencies.Seats webApplicationSeats(SeatRestrictionPort restrictions) {
        return new RoomApplicationDependencies.Seats() {
            @Override public void lockRoom(String room) { restrictions.lock(new Target(room, null)); }

            @Override public void restrict(RoomApplicationDependencies.SeatChange change) {
                var slot = change.slot();
                restrictions.apply(new Apply(change.operationId().toString(), approvalSource(change),
                        new Target(slot.roomId(), null), slot.start(), slot.end(), change.actor()));
            }

            @Override public void release(RoomApplicationDependencies.SeatChange change) {
                restrictions.release(approvalSource(change), new Target(change.slot().roomId(), null), change.actor());
            }

            private Source approvalSource(RoomApplicationDependencies.SeatChange change) {
                return new Source(SourceType.M2_APPROVAL, change.applicationId().toString());
            }
        };
    }

    @Bean
    MaintenanceDependencies.Policy webRepairPolicy(ResourceFactsPort facts, PlatformFacts platform) {
        return new MaintenanceDependencies.Policy() {
            @Override
            public void requireAllowed(String actor, Action action, Resource resource, String reporter,
                                       String technician, Instant at) {
                var room = facts.room(resource.roomId()).orElseThrow(() -> new IllegalArgumentException("教室不存在"));
                if (action == Action.REPORT && platform.retired(room.id(), null, at)) {
                    throw new IllegalArgumentException("教室已注销");
                }
                if (resource instanceof SeatRef seat
                        && (platform.seat(room.id(), seat.seatId()).isEmpty()
                        || (action == Action.REPORT && !platform.seatAvailable(room.id(), seat.seatId(),
                                at, at.plusNanos(1000))))) {
                    throw new IllegalArgumentException("座位不属于该教室");
                }
                boolean manager = facts.canManageRoom(actor, room.id());
                boolean system = hasRole(facts, actor, Role.SYSTEM_ADMIN);
                boolean reports = actor.equals(reporter);
                boolean repairs = actor.equals(technician) && facts.allowsTechnician(actor, room.id());
                boolean allowed = switch (action) {
                    case REPORT -> manager || system || hasRole(facts, actor, Role.STUDENT);
                    case VIEW -> reports || repairs || manager || system;
                    case ASSIGN, INSPECT -> manager;
                    case START, PROGRESS, COMPLETE -> repairs;
                    case CANCEL, EVALUATE -> reports;
                };
                if (!allowed) throw new SecurityException("当前账号没有该工单操作权限");
            }

            @Override public void requireTechnician(String actor, String room, Instant at) {
                if (!facts.allowsTechnician(actor, room)) throw new SecurityException("维修员无对应教室权限");
            }

            @Override public List<String> systemAdministrators(Instant at) {
                return platform.usersWithRole(PlatformFacts.Role.SYSTEM_ADMIN);
            }
        };
    }

    @Bean
    MaintenanceDependencies.Seats webRepairSeats(SeatRestrictionPort restrictions) {
        return new MaintenanceDependencies.Seats() {
            @Override public void lock(Resource resource) {
                restrictions.lock(target(resource));
            }

            @Override public void restrict(MaintenanceDependencies.RepairEffect effect) {
                restrictions.apply(new Apply(effect.workOrderId().toString(), repairSource(effect),
                        target(effect.resource()), null, null, effect.actor()));
            }

            @Override public void release(MaintenanceDependencies.RepairEffect effect) {
                restrictions.release(repairSource(effect), target(effect.resource()), effect.actor());
            }

            @Override public Optional<Instant> protectedUseEnd(Resource resource, Instant at) {
                return restrictions.protectedUseEnd(target(resource), at);
            }

            private Source repairSource(MaintenanceDependencies.RepairEffect effect) {
                return new Source(SourceType.M3_REPAIR, effect.workOrderId().toString());
            }
        };
    }

    @Bean
    MaintenanceDependencies.Applications webRepairApplications(ObjectProvider<RoomApplications> applications) {
        return new MaintenanceDependencies.Applications() {
            @Override public void cancelFuture(MaintenanceDependencies.RepairEffect effect) {
                applications.getObject().invalidate(new RoomApplications.Invalidation(effect.workOrderId(),
                        new RoomApplications.Slot(effect.resource().roomId(), effect.at(), END_OF_DEMO_RANGE),
                        RoomApplications.Disruption.ROOM_REPAIR, effect.actor()));
            }

            @Override public Optional<Instant> protectedUseEnd(String room, Instant at) {
                return applications.getObject().activeUntilUnderRoomLock(room, at);
            }
        };
    }

    @Bean
    MaintenanceDependencies.Audit webRepairAudit(AuditPort audit) {
        return (order, action, actor, at) ->
                audit.record("M3", "REPAIR_ORDER", order.toString(), action, actor, at);
    }

    private static boolean hasRole(ResourceFactsPort facts, String actor, Role role) {
        return facts.actor(actor).filter(user -> user.role() == role).isPresent();
    }

    private static Target target(Resource resource) {
        return new Target(resource.roomId(), resource instanceof SeatRef seat ? seat.seatId() : null);
    }
}
