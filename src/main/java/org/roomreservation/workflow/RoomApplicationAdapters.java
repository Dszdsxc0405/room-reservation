package org.roomreservation.workflow;

import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Role;
import org.roomreservation.roomapplication.RoomApplicationDependencies.ApplicantKind;
import org.roomreservation.roomapplication.RoomApplicationDependencies.Eligibility;
import org.roomreservation.roomapplication.RoomApplicationDependencies.Policy;
import org.roomreservation.roomapplication.RoomApplicationDependencies.RepairStatus;
import org.roomreservation.roomapplication.RoomApplicationDependencies.Repairs;
import org.roomreservation.roomapplication.RoomApplicationDependencies.SeatChange;
import org.roomreservation.roomapplication.RoomApplicationDependencies.Seats;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.SeatRestrictionPort.Apply;
import org.roomreservation.seatbooking.SeatRestrictionPort.Source;
import org.roomreservation.seatbooking.SeatRestrictionPort.SourceType;
import org.roomreservation.seatbooking.SeatRestrictionPort.Target;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Real M2 dependencies: D facts, M3 repair status and M1 restrictions (contract 14/16). */
@Configuration(proxyBeanMethods = false)
@Profile("!m2-demo")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class RoomApplicationAdapters {
    @Bean
    Policy m2Policy(PlatformFacts platform) {
        return new Policy() {
            @Override
            public Eligibility eligibility(String applicant, Slot slot) {
                var actor = platform.actor(applicant);
                ApplicantKind kind = actor.map(a -> switch (a.kind()) {
                    case STUDENT -> ApplicantKind.STUDENT;
                    case STAFF -> ApplicantKind.STAFF;
                }).orElse(ApplicantKind.OTHER);
                var room = platform.room(slot.roomId()).filter(PlatformFacts.Room::active);
                var retired = room.isEmpty() ? java.util.List.<String>of() : platform.seats(slot.roomId()).stream()
                        .filter(seat -> !seat.active() || !platform.seatAvailable(
                                slot.roomId(), seat.seatId(), slot.start(), slot.end()))
                        .map(PlatformFacts.Seat::seatId).toList();
                return new Eligibility(kind, actor.map(PlatformFacts.Actor::department).orElse(null),
                        room.isPresent(), room.map(PlatformFacts.Room::department).orElse(null),
                        platform.isOpen(slot.roomId(), slot.start(), slot.end()),
                        platform.policy().roomMaxHours(), retired);
            }

            @Override
            public boolean canReview(String reviewer, String roomId, State stage) {
                if (platform.room(roomId).isEmpty()) return false;
                return switch (stage) {
                    case ROOM_REVIEW -> platform.hasRoomGrant(reviewer, roomId, Role.ROOM_ADMIN);
                    case SYSTEM_REVIEW -> platform.actor(reviewer).map(a -> a.has(Role.SYSTEM_ADMIN)).orElse(false);
                    default -> false;
                };
            }
        };
    }

    @Bean
    Repairs m2Repairs(ObjectProvider<MaintenancePort> maintenance) {
        return slot -> {
            var restrictions = maintenance.getObject().restrictions(slot.roomId());
            return new RepairStatus(restrictions.roomBlocked(), restrictions.unavailableSeats());
        };
    }

    @Bean
    Seats m2Seats(SeatRestrictionPort restrictions) {
        return new Seats() {
            @Override
            public void lockRoom(String roomId) {
                restrictions.lock(new Target(roomId, null));
            }

            @Override
            public void restrict(SeatChange change) {
                restrictions.apply(new Apply(change.operationId().toString(), source(change),
                        new Target(change.slot().roomId(), null), change.slot().start(), change.slot().end(),
                        change.actor()));
            }

            @Override
            public void release(SeatChange change) {
                restrictions.release(source(change), new Target(change.slot().roomId(), null), change.actor());
            }

            private Source source(SeatChange change) {
                return new Source(SourceType.M2_APPROVAL, change.applicationId().toString());
            }
        };
    }
}
