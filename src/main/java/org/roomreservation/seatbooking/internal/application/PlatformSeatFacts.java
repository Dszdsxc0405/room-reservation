package org.roomreservation.seatbooking.internal.application;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.roomreservation.platform.ResourceFactsPort;
import org.roomreservation.platform.ResourceFactsPort.Room;
import org.roomreservation.platform.ResourceFactsPort.Role;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Demo booking checks use the same interval-aware D facts as the catalogue. */
@Component
@Profile("web-demo")
class PlatformSeatFacts implements SeatAvailabilityFacts {
    private final ResourceFactsPort resources;

    PlatformSeatFacts(ResourceFactsPort resources) {
        this.resources = resources;
    }

    @Override
    public Policy policyForStudent(String student, Instant at) {
        if (resources.actor(student).filter(actor -> actor.role() == Role.STUDENT).isEmpty()) {
            throw new SecurityException("仅学生可预约座位");
        }
        return policy();
    }

    @Override
    public List<Seat> eligibleSeats(String student, Instant start, Instant end, Instant at) {
        return resources.rooms().stream().filter(room -> permits(student, room, start, end))
                .flatMap(room -> room.seats().stream()
                        .filter(seat -> resources.seatAvailable(room.id(), seat.id(), start, end))
                        .map(seat -> new Seat(room.id(), seat.id(), seat.powerOutlet())))
                .toList();
    }

    @Override
    public LockedSeatFacts lockSeatFacts(String student, String room, String seat, Instant start, Instant end) {
        return at -> resources.room(room).filter(current -> permits(student, current, start, end))
                .filter(current -> current.seats().stream().anyMatch(value -> value.id().equals(seat)))
                .filter(current -> resources.seatAvailable(room, seat, start, end))
                .map(current -> policy());
    }

    private boolean permits(String student, Room room, Instant start, Instant end) {
        return resources.actor(student).filter(actor -> actor.role() == Role.STUDENT)
                .filter(actor -> room.department() == null || Objects.equals(room.department(), actor.department()))
                .isPresent() && resources.open(room.id(), start, end);
    }

    private Policy policy() {
        return new Policy(resources.schoolZone(), resources.personalMaxHours());
    }
}
