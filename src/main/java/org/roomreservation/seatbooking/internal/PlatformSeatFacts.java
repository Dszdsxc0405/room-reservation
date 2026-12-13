package org.roomreservation.seatbooking.internal;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Actor;
import org.roomreservation.platform.PlatformFacts.Room;
import org.roomreservation.platform.PlatformFacts.UserKind;
import org.roomreservation.seatbooking.internal.application.SeatAvailabilityFacts;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings.BookingRejected;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings.Rejection;

/** M1's boundary adapter onto D's public facts. */
final class PlatformSeatFacts implements SeatAvailabilityFacts {
    private final PlatformFacts platform;

    PlatformSeatFacts(PlatformFacts platform) {
        this.platform = Objects.requireNonNull(platform);
    }

    @Override
    public Policy policyForStudent(String studentId, Instant at) {
        student(studentId).orElseThrow(() -> new BookingRejected(Rejection.NOT_ELIGIBLE));
        return currentPolicy();
    }

    @Override
    public List<Seat> eligibleSeats(String studentId, Instant start, Instant end, Instant at) {
        var student = student(studentId).orElseThrow(() -> new BookingRejected(Rejection.NOT_ELIGIBLE));
        return platform.rooms().stream()
                .filter(room -> visible(room, student) && platform.isOpen(room.roomId(), start, end))
                .flatMap(room -> platform.seats(room.roomId()).stream())
                .filter(seat -> seat.active() && platform.seatAvailable(seat.roomId(), seat.seatId(), start, end))
                .map(seat -> new Seat(seat.roomId(), seat.seatId(), seat.powerOutlet()))
                .toList();
    }

    @Override
    public LockedSeatFacts lockSeatFacts(String studentId, String roomId, String seatId, Instant start, Instant end) {
        // These reads run inside M1's booking transaction, so D takes share locks until commit.
        var student = student(studentId);
        var room = platform.room(roomId);
        boolean open = platform.isOpen(roomId, start, end);
        var policy = currentPolicy();
        boolean eligible = student.isPresent() && room.isPresent() && visible(room.get(), student.get())
                && open && platform.seatAvailable(roomId, seatId, start, end);
        return decisionAt -> eligible ? Optional.of(policy) : Optional.empty();
    }

    private Optional<Actor> student(String studentId) {
        return platform.actor(studentId).filter(actor -> actor.kind() == UserKind.STUDENT);
    }

    private Policy currentPolicy() {
        var policy = platform.policy();
        return new Policy(policy.zone(), policy.personalMaxHours());
    }

    /** BP-01 R-02: campus-wide rooms, or rooms of the student's own department. */
    private static boolean visible(Room room, Actor student) {
        return room.active() && (room.department() == null || room.department().equals(student.department()));
    }
}
