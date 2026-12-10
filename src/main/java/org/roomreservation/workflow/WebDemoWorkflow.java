package org.roomreservation.workflow;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.roomreservation.maintenance.MaintenanceDependencies;
import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.maintenance.MaintenancePort.Action;
import org.roomreservation.maintenance.MaintenancePort.Resource;
import org.roomreservation.maintenance.MaintenancePort.SeatRef;
import org.roomreservation.platform.ResourceFactsPort;
import org.roomreservation.platform.ResourceFactsPort.Role;
import org.roomreservation.roomapplication.RoomApplicationDependencies;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.roomreservation.seatbooking.RoomBookingLock;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.SeatRestrictionPort.Change;
import org.roomreservation.seatbooking.SeatRestrictionPort.Source;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("web-demo")
class WebDemoWorkflow {
    private static final Instant END_OF_DEMO_RANGE = Instant.parse("9999-12-31T00:00:00Z");

    @Bean
    RoomApplicationDependencies.Policy webApplicationPolicy(ResourceFactsPort facts) {
        return new RoomApplicationDependencies.Policy() {
            @Override
            public RoomApplicationDependencies.Eligibility eligibility(String id, RoomApplications.Slot slot) {
                var actor = facts.actor(id).orElseThrow(() -> new SecurityException("账号不可用"));
                var kind = switch (actor.role()) {
                    case STUDENT -> RoomApplicationDependencies.ApplicantKind.STUDENT;
                    case STAFF -> RoomApplicationDependencies.ApplicantKind.STAFF;
                    default -> RoomApplicationDependencies.ApplicantKind.OTHER;
                };
                var room = facts.room(slot.roomId());
                return new RoomApplicationDependencies.Eligibility(kind, actor.department(), room.isPresent(),
                        room.map(ResourceFactsPort.Room::department).orElse(null),
                        facts.open(slot.roomId(), slot.start(), slot.end()), facts.roomMaxHours(), List.of());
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
    RoomApplicationDependencies.Seats webApplicationSeats(RoomBookingLock locks, SeatRestrictionPort restrictions) {
        return new RoomApplicationDependencies.Seats() {
            @Override public void lockRoom(String room) { locks.roomExclusive(room); }

            @Override public void restrict(RoomApplicationDependencies.SeatChange change) {
                restrictions.apply(approvalChange(change));
            }

            @Override public void release(RoomApplicationDependencies.SeatChange change) {
                restrictions.release(approvalChange(change));
            }

            private Change approvalChange(RoomApplicationDependencies.SeatChange change) {
                var slot = change.slot();
                return new Change(Source.M2_APPROVAL, change.applicationId().toString(), slot.roomId(), null,
                        slot.start(), slot.end(), change.at());
            }
        };
    }

    @Bean
    MaintenanceDependencies.Policy webRepairPolicy(ResourceFactsPort facts) {
        return new MaintenanceDependencies.Policy() {
            @Override
            public void requireAllowed(String actor, Action action, Resource resource, String reporter,
                                       String technician, Instant at) {
                var room = facts.room(resource.roomId()).orElseThrow(() -> new IllegalArgumentException("教室不存在"));
                if (resource instanceof SeatRef seat
                        && room.seats().stream().noneMatch(candidate -> candidate.id().equals(seat.seatId()))) {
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
                return List.of("system-admin");
            }
        };
    }

    @Bean
    MaintenanceDependencies.Seats webRepairSeats(SeatRestrictionPort restrictions) {
        return new MaintenanceDependencies.Seats() {
            @Override public void lock(Resource resource) {
                restrictions.lockRepairResource(resource.roomId(), seatId(resource));
            }

            @Override public void restrict(MaintenanceDependencies.RepairEffect effect) {
                restrictions.apply(repairChange(effect));
            }

            @Override public void release(MaintenanceDependencies.RepairEffect effect) {
                restrictions.release(repairChange(effect));
            }

            @Override public Optional<Instant> protectedUseEnd(Resource resource, Instant at) {
                return restrictions.protectedUseEnd(resource.roomId(), seatId(resource), at);
            }

            private Change repairChange(MaintenanceDependencies.RepairEffect effect) {
                return new Change(Source.M3_REPAIR, effect.workOrderId().toString(), effect.resource().roomId(),
                        seatId(effect.resource()), null, null, effect.at());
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
    MaintenanceDependencies.Audit webRepairAudit() {
        // F can supply a durable, transactional implementation through this existing port.
        return (order, action, actor, at) -> { };
    }

    private static boolean hasRole(ResourceFactsPort facts, String actor, Role role) {
        return facts.actor(actor).filter(user -> user.role() == role).isPresent();
    }

    private static String seatId(Resource resource) {
        return resource instanceof SeatRef seat ? seat.seatId() : null;
    }
}
