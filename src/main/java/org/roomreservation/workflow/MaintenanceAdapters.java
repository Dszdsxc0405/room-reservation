package org.roomreservation.workflow;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import org.roomreservation.maintenance.MaintenanceDependencies.Applications;
import org.roomreservation.maintenance.MaintenanceDependencies.Audit;
import org.roomreservation.maintenance.MaintenanceDependencies.Policy;
import org.roomreservation.maintenance.MaintenanceDependencies.RepairEffect;
import org.roomreservation.maintenance.MaintenanceDependencies.Seats;
import org.roomreservation.maintenance.MaintenancePort.Action;
import org.roomreservation.maintenance.MaintenancePort.Resource;
import org.roomreservation.maintenance.MaintenancePort.SeatRef;
import org.roomreservation.platform.AuditPort;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Role;
import org.roomreservation.platform.PlatformFacts.UserKind;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplications.Disruption;
import org.roomreservation.roomapplication.RoomApplications.Invalidation;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.SeatRestrictionPort.Apply;
import org.roomreservation.seatbooking.SeatRestrictionPort.Source;
import org.roomreservation.seatbooking.SeatRestrictionPort.SourceType;
import org.roomreservation.seatbooking.SeatRestrictionPort.Target;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Real M3 dependencies: D authorization and audit, M1 restrictions, M2 room-application handling. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class MaintenanceAdapters {
    /**
     * Room applications can be submitted at most three days ahead (BP-06), so this window covers
     * every future application that a room repair must revoke or cancel.
     */
    static final Duration APPLICATION_HORIZON = Duration.ofDays(30);

    @Bean
    Policy m3Policy(PlatformFacts platform) {
        return new Policy() {
            @Override
            public void requireAllowed(String actor, Action action, Resource resource, String reporter,
                                       String technician, Instant at) {
                var room = platform.room(resource.roomId())
                        .orElseThrow(() -> new NoSuchElementException("RESOURCE_NOT_FOUND"));
                if (resource instanceof SeatRef seat) {
                    var found = platform.seat(seat.roomId(), seat.seatId())
                            .orElseThrow(() -> new NoSuchElementException("RESOURCE_NOT_FOUND"));
                    if (action == Action.REPORT && !platform.seatAvailable(found.roomId(), found.seatId(),
                            at, at.plusNanos(1000))) {
                        throw new IllegalArgumentException("The seat is retired");
                    }
                }
                if (action == Action.REPORT && (!room.active() || platform.retired(room.roomId(), null, at))) throw new IllegalArgumentException("The room is retired");
                var user = platform.actor(actor).orElseThrow(() -> new SecurityException("PERMISSION_DENIED"));
                boolean roomAdmin = platform.hasRoomGrant(actor, room.roomId(), Role.ROOM_ADMIN);
                boolean allowed = switch (action) {
                    // BP-07 AC-20: students or administrators report.
                    case REPORT -> user.kind() == UserKind.STUDENT || user.has(Role.SYSTEM_ADMIN) || roomAdmin;
                    case VIEW -> actor.equals(reporter) || actor.equals(technician) || roomAdmin
                            || user.has(Role.SYSTEM_ADMIN);
                    case ASSIGN, INSPECT -> roomAdmin;
                    case START, PROGRESS, COMPLETE ->
                            actor.equals(technician) && platform.hasRoomGrant(actor, room.roomId(), Role.TECHNICIAN);
                    case CANCEL, EVALUATE -> actor.equals(reporter);
                };
                if (!allowed) throw new SecurityException("PERMISSION_DENIED");
            }

            @Override
            public void requireTechnician(String actor, String roomId, Instant at) {
                if (!platform.hasRoomGrant(actor, roomId, Role.TECHNICIAN)) {
                    throw new IllegalArgumentException("The assignee is not a technician for this room");
                }
            }

            @Override
            public List<String> systemAdministrators(Instant at) {
                return platform.usersWithRole(Role.SYSTEM_ADMIN);
            }
        };
    }

    @Bean
    Seats m3Seats(SeatRestrictionPort restrictions) {
        return new Seats() {
            @Override
            public void lock(Resource resource) {
                restrictions.lock(target(resource));
            }

            @Override
            public void restrict(RepairEffect effect) {
                restrictions.apply(new Apply(effect.workOrderId().toString(), source(effect),
                        target(effect.resource()), null, null, effect.actor()));
            }

            @Override
            public void release(RepairEffect effect) {
                restrictions.release(source(effect), target(effect.resource()), effect.actor());
            }

            @Override
            public Optional<Instant> protectedUseEnd(Resource resource, Instant at) {
                return restrictions.protectedUseEnd(target(resource), at);
            }

            private Source source(RepairEffect effect) {
                return new Source(SourceType.M3_REPAIR, effect.workOrderId().toString());
            }
        };
    }

    @Bean
    Applications m3Applications(ObjectProvider<RoomApplications> applications) {
        return new Applications() {
            @Override
            public void cancelFuture(RepairEffect effect) {
                var slot = new Slot(effect.resource().roomId(), effect.at(), effect.at().plus(APPLICATION_HORIZON));
                applications.getObject().invalidate(new Invalidation(effect.workOrderId(), slot,
                        Disruption.ROOM_REPAIR, effect.actor()));
            }

            @Override
            public Optional<Instant> protectedUseEnd(String roomId, Instant at) {
                return applications.getObject().activeUntil(roomId);
            }
        };
    }

    @Bean
    Audit m3Audit(AuditPort audit) {
        return (workOrderId, action, actor, at) ->
                audit.record("M3", "REPAIR_ORDER", workOrderId.toString(), action, actor, at);
    }

    private static Target target(Resource resource) {
        Objects.requireNonNull(resource, "resource");
        return new Target(resource.roomId(), resource instanceof SeatRef seat ? seat.seatId() : null);
    }
}
