package org.roomreservation.seatbooking.internal.persistence;

import java.sql.SQLException;
import java.time.Instant;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.roomreservation.seatbooking.internal.application.SeatAvailabilityFacts;
import org.roomreservation.seatbooking.internal.application.SeatAvailabilityFacts.Seat;
import org.roomreservation.seatbooking.internal.application.SeatBookingWindow;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** M1-only booking write path. Student IDs come from the authenticated application entry point. */
public final class JdbcSeatBookings {
    public enum Rejection { INVALID_WINDOW, NOT_ELIGIBLE, OCCUPIED }
    public record CreatedBooking(String bookingId) {}

    public static final class BookingRejected extends RuntimeException {
        private final Rejection reason;

        public BookingRejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() {
            return reason;
        }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final BookingCoordinationLocks locks;
    private final SeatAvailabilityFacts facts;
    private final InstantSource clock;

    public JdbcSeatBookings(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                            BookingCoordinationLocks locks, SeatAvailabilityFacts facts, InstantSource clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = new TransactionTemplate(transactionManager);
        this.locks = Objects.requireNonNull(locks);
        this.facts = Objects.requireNonNull(facts);
        this.clock = Objects.requireNonNull(clock);
    }

    public List<Seat> search(String studentId, SeatBookingWindow window, boolean requiresOutlet) {
        requireId(studentId);
        var at = clock.instant();
        if (!window.allowedAt(at, facts.policyForStudent(studentId, at))) {
            throw new BookingRejected(Rejection.INVALID_WINDOW);
        }
        if (studentHasOverlap(studentId, window)) {
            return List.of();
        }
        return facts.eligibleSeats(studentId, window.start(), window.end(), at).stream()
                .filter(seat -> !requiresOutlet || seat.powerOutlet())
                .filter(seat -> !seatHasOverlap(seat.roomId(), seat.seatId(), window))
                .toList();
    }

    public CreatedBooking create(String studentId, String roomId, String seatId,
                                 SeatBookingWindow window) {
        requireId(studentId);
        requireId(roomId);
        requireId(seatId);
        try {
            return transactions.execute(status -> {
                locks.roomShared(roomId);
                locks.studentExclusive(studentId);
                locks.seatExclusive(roomId, seatId);
                var lockedFacts = facts.lockSeatFacts(studentId, roomId, seatId, window.start(), window.end());
                // A wait for D's facts may cross the booking start or a school-day boundary.
                var at = clock.instant();
                var policy = lockedFacts.policyIfEligible(at)
                        .orElseThrow(() -> new BookingRejected(Rejection.NOT_ELIGIBLE));
                if (!window.allowedAt(at, policy)) {
                    throw new BookingRejected(Rejection.INVALID_WINDOW);
                }
                if (studentHasOverlap(studentId, window) || seatHasOverlap(roomId, seatId, window)) {
                    throw new BookingRejected(Rejection.OCCUPIED);
                }
                String bookingId = UUID.randomUUID().toString();
                jdbc.update("""
                        INSERT INTO m1_booking (booking_id, student_id, room_id, seat_id,
                            starts_at, ends_at, use_local_date, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """, bookingId, studentId, roomId, seatId, utc(window.start()),
                        utc(window.end()), window.start().atZone(policy.schoolZone()).toLocalDate(), utc(at));
                return new CreatedBooking(bookingId);
            });
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql
                    && "23P01".equals(sql.getSQLState())) {
                throw new BookingRejected(Rejection.OCCUPIED);
            }
            throw failure;
        }
    }

    private boolean studentHasOverlap(String studentId, SeatBookingWindow window) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM m1_booking
                 WHERE status = 'ACTIVE' AND student_id = ?
                   AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)'))
                """, Boolean.class, studentId, utc(window.start()), utc(window.end())));
    }

    private boolean seatHasOverlap(String roomId, String seatId, SeatBookingWindow window) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM m1_booking
                    WHERE status = 'ACTIVE' AND room_id = ? AND seat_id = ?
                      AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                    UNION ALL
                    SELECT 1 FROM m1_seat_restriction
                    WHERE released_at IS NULL AND room_id = ? AND (seat_id IS NULL OR seat_id = ?)
                      AND tstzrange(effective_start, effective_end, '[)') && tstzrange(?, ?, '[)')
                )
                """, Boolean.class, roomId, seatId, utc(window.start()), utc(window.end()),
                roomId, seatId, utc(window.start()), utc(window.end())));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Business ID must be present");
        }
    }
}
