package org.roomreservation.seatbooking.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.internal.application.SeatAvailabilityFacts;
import org.roomreservation.seatbooking.internal.application.SeatBookingWindow;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings.BookingRejected;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings.Rejection;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictionStore.InsertResult;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictionStore.Source;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictionStore.SourceType;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictionStore.Target;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SeatBookingPostgresIT {
    private static final Instant NOW = Instant.parse("2026-11-20T01:00:00Z");
    private static final SeatBookingWindow WINDOW = new SeatBookingWindow(
            Instant.parse("2026-11-20T02:00:00Z"), Instant.parse("2026-11-20T04:00:00Z"));
    private final String room = UUID.randomUUID().toString();
    private final String student = UUID.randomUUID().toString();
    private final String otherStudent = UUID.randomUUID().toString();
    private final BookingFacts facts = new BookingFacts();
    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    private JdbcSeatBookings bookings;
    private JdbcSeatRestrictionStore restrictions;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        var locks = new BookingCoordinationLocks(jdbc);
        transactions = new TransactionTemplate(transactionManager);
        bookings = new JdbcSeatBookings(jdbc, transactionManager, locks, facts, now::get);
        restrictions = new JdbcSeatRestrictionStore(jdbc, locks);
    }

    @AfterEach
    void cleanRows() {
        transactions.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM m1_booking WHERE room_id = ?", room);
            jdbc.update("DELETE FROM m1_seat_restriction WHERE room_id = ?", room);
            jdbc.update("DELETE FROM m1_seat_coord_lock WHERE room_id = ?", room);
            jdbc.update("DELETE FROM m1_room_coord_lock WHERE room_id = ?", room);
            jdbc.update("DELETE FROM m1_student_coord_lock WHERE student_id IN (?, ?)", student, otherStudent);
        });
    }

    @Test
    void databaseRejectsAFutureStartForAnImmediateRestriction() {
        var failure = assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO m1_seat_restriction (source_type, source_id, room_id, seat_id,
                    effective_start, applied_at, immediate)
                VALUES ('D_SEAT_RETIREMENT', ?, ?, 'A',
                    TIMESTAMPTZ '2026-11-20T02:00:00Z', TIMESTAMPTZ '2026-11-20T01:00:00Z', true)
                """, room, room));
        assertTrue(failure.getMostSpecificCause().getMessage().contains("m1_restriction_immediate_start"));
    }

    @Test
    void submissionEndingAtNextLocalMidnightCreatesNoBooking() {
        var midnight = new SeatBookingWindow(Instant.parse("2026-11-20T15:00:00Z"),
                Instant.parse("2026-11-20T16:00:00Z"));
        facts.openUntil = midnight.end();
        assertEquals(Rejection.INVALID_WINDOW, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "A", midnight)).reason());
        assertEquals(0, bookingCount());
    }

    @Test
    void rechecksOpeningAndExactSeatBeforeWriting() {
        assertEquals(List.of(new SeatAvailabilityFacts.Seat(room, "A", true)),
                bookings.search(student, WINDOW, true));
        facts.openUntil = WINDOW.start().plusSeconds(3600);
        assertEquals(Rejection.NOT_ELIGIBLE, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "A", WINDOW)).reason());
        assertEquals(0, bookingCount());

        facts.openUntil = WINDOW.end();
        assertEquals(Rejection.NOT_ELIGIBLE, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "unregistered", WINDOW)).reason());
        var created = bookings.create(student, room, "A", WINDOW);
        assertEquals(student, jdbc.queryForObject("SELECT student_id FROM m1_booking WHERE booking_id = ?",
                String.class, created.bookingId()));
        assertEquals(Rejection.OCCUPIED, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "B", WINDOW)).reason());
        assertEquals(1, bookingCount());
    }

    @Test
    void storedBookingInstantsAreIndependentOfTheDatabaseSessionZone() {
        transactions.executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL TIME ZONE 'America/New_York'");
            var booking = bookings.create(student, room, "A", WINDOW);
            jdbc.queryForObject("""
                    SELECT starts_at, ends_at, created_at, status FROM m1_booking WHERE booking_id = ?
                    """, (row, number) -> {
                assertEquals(WINDOW.start(), row.getObject("starts_at", OffsetDateTime.class).toInstant());
                assertEquals(WINDOW.end(), row.getObject("ends_at", OffsetDateTime.class).toInstant());
                assertEquals(NOW, row.getObject("created_at", OffsetDateTime.class).toInstant());
                assertEquals("ACTIVE", row.getString("status"));
                return row.getString("status");
            }, booking.bookingId());
        });
        assertEquals(Rejection.OCCUPIED, assertThrows(BookingRejected.class,
                () -> bookings.create(otherStudent, room, "A", WINDOW)).reason());
    }

    @Test
    void rejectsAWindowThatStartsWhileWaitingForFacts() {
        facts.onLock = () -> now.set(WINDOW.start());
        assertEquals(Rejection.INVALID_WINDOW, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "A", WINDOW)).reason());
        assertEquals(WINDOW.start(), facts.decisionAt);
        assertEquals(0, bookingCount());
    }

    @Test
    void concurrentRequestsLeaveExactlyOneSeatBooking() throws Exception {
        assertOneBookingWins(student, "A", otherStudent, "A");
    }

    @Test
    void concurrentRequestsForOneStudentCannotBookTwoSeats() throws Exception {
        assertOneBookingWins(student, "A", student, "B");
    }

    private void assertOneBookingWins(String firstStudent, String firstSeat,
                                      String secondStudent, String secondSeat) throws Exception {
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return tryBooking(firstStudent, firstSeat);
            });
            var second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return tryBooking(secondStudent, secondSeat);
            });
            assertEquals(1, first.get(10, TimeUnit.SECONDS) + second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, bookingCount());
    }

    @Test
    void releasesOnlyTheMatchingSourceAndDoesNotReviveItOnReplay() {
        var approval = new Source(SourceType.M2_APPROVAL, room);
        var repair = new Source(SourceType.M3_REPAIR, room);
        var roomTarget = new Target(room, null);
        var seatTarget = new Target(room, "A");
        transactions.executeWithoutResult(status -> {
            assertEquals(InsertResult.INSERTED,
                    restrictions.insert(approval, roomTarget, WINDOW.start(), WINDOW.end(), NOW));
            assertEquals(InsertResult.INSERTED, restrictions.insert(repair, seatTarget, null, null, NOW));
        });
        assertTrue(bookings.search(student, WINDOW, false).isEmpty());
        transactions.executeWithoutResult(status -> {
            assertEquals(Optional.empty(), restrictions.release(approval, seatTarget, NOW));
            assertEquals(Optional.of(NOW), restrictions.release(approval, roomTarget, NOW));
            assertEquals(InsertResult.REPLAY,
                    restrictions.insert(approval, roomTarget, WINDOW.start(), WINDOW.end(), NOW));
            assertEquals(InsertResult.SOURCE_CONFLICT,
                    restrictions.insert(approval, roomTarget, WINDOW.start(), WINDOW.end().plusSeconds(3600), NOW));
            assertEquals(InsertResult.REPLAY, restrictions.insert(repair, seatTarget, null, null, NOW.plusSeconds(1)));
            assertEquals(InsertResult.SOURCE_CONFLICT,
                    restrictions.insert(repair, roomTarget, null, null, NOW.plusSeconds(1)));
        });
        String firstReleaseVersion = approvalRowVersion();
        Instant retryAt = NOW.plusSeconds(1);
        transactions.executeWithoutResult(status -> {
            assertEquals(Optional.of(NOW), restrictions.release(approval, roomTarget, retryAt));
            assertEquals(Optional.empty(), restrictions.release(approval, seatTarget, retryAt));
            assertEquals(Optional.empty(), restrictions.release(repair, roomTarget, retryAt));
            var unknown = new Source(SourceType.M2_APPROVAL, room + "-unknown");
            assertEquals(Optional.empty(), restrictions.release(unknown, roomTarget, retryAt));
        });
        assertEquals(firstReleaseVersion, approvalRowVersion());
        assertEquals(List.of(new SeatAvailabilityFacts.Seat(room, "B", false)),
                bookings.search(student, WINDOW, false));
        assertEquals(Rejection.OCCUPIED, assertThrows(BookingRejected.class,
                () -> bookings.create(student, room, "A", WINDOW)).reason());
    }

    private String approvalRowVersion() {
        return jdbc.queryForObject("""
                SELECT xmin::text FROM m1_seat_restriction
                WHERE source_type = 'M2_APPROVAL' AND source_id = ?
                """, String.class, room);
    }

    private int tryBooking(String studentId, String seatId) {
        try {
            bookings.create(studentId, room, seatId, WINDOW);
            return 1;
        } catch (BookingRejected failure) {
            assertEquals(Rejection.OCCUPIED, failure.reason());
            return 0;
        }
    }

    @Test
    void repairUsesPostLockTimeAndReplaysTheSameTimeout() {
        transactions.executeWithoutResult(tx -> {
            var id = bookings.create(student, room, "A", WINDOW).bookingId();
            var deadline = WINDOW.start().plusSeconds(900);
            var times = new java.util.concurrent.atomic.AtomicInteger();
            var port = new JdbcSeatRestrictions(jdbc, new BookingCoordinationLocks(jdbc),
                    notice -> { throw new AssertionError("not a repair cancellation"); },
                    (booking, recipient, at) -> assertEquals(deadline.plusSeconds(1), at),
                    () -> deadline.plusSeconds(times.getAndIncrement()));
            var source = new SeatRestrictionPort.Source(SeatRestrictionPort.SourceType.M3_REPAIR, room);
            var command = new SeatRestrictionPort.Apply(room, source,
                    new SeatRestrictionPort.Target(room, "A"), null, null, "technician");
            var first = port.apply(command);
            assertEquals(List.of(id), first.cancelledBookingIds());
            var replay = port.apply(command);
            assertTrue(replay.replay());
            assertEquals(first.cancelledBookingIds(), replay.cancelledBookingIds());
            assertEquals("NO_SHOW", jdbc.queryForObject(
                    "SELECT cancel_reason FROM m1_booking JOIN m1_no_show_violation USING(booking_id) WHERE booking_id=?",
                    String.class, id));
            tx.setRollbackOnly();
        });
    }

    @Test
    void roomClosureRecordsItsOwnCancellationReasonAndNotice() {
        transactions.executeWithoutResult(tx -> {
            var id = bookings.create(student, room, "A", WINDOW).bookingId();
            var messages = new java.util.ArrayList<String>();
            var port = new JdbcSeatRestrictions(jdbc, new BookingCoordinationLocks(jdbc),
                    notice -> {
                        messages.add(notice.content());
                        return 1L;
                    },
                    (booking, recipient, at) -> { throw new AssertionError("not a no-show"); }, now::get);
            port.applyManagementChange(UUID.randomUUID().toString(), room, null, NOW, NOW,
                    "admin", false, true, (start, end) -> true);
            assertEquals("ROOM_CLOSURE", jdbc.queryForObject(
                    "SELECT cancel_reason FROM m1_booking WHERE booking_id = ?", String.class, id));
            assertEquals(List.of("你的座位预约因教室停用已取消，不记违约。"), messages);
            tx.setRollbackOnly();
        });
    }

    private int bookingCount() {
        return jdbc.queryForObject("SELECT count(*) FROM m1_booking WHERE room_id = ?", Integer.class, room);
    }

    private class BookingFacts implements SeatAvailabilityFacts {
        private final Policy policy = new Policy(ZoneId.of("Asia/Shanghai"), 4);
        Instant openUntil = WINDOW.end();
        Runnable onLock = () -> {};
        volatile Instant decisionAt;

        @Override
        public Policy policyForStudent(String studentId, Instant at) {
            return policy;
        }

        @Override
        public List<Seat> eligibleSeats(String studentId, Instant start, Instant end, Instant at) {
            if (end.isAfter(openUntil)) {
                return List.of();
            }
            return List.of(new Seat(room, "A", true), new Seat(room, "B", false));
        }

        @Override
        public LockedSeatFacts lockSeatFacts(String studentId, String roomId, String seatId,
                                             Instant start, Instant end) {
            onLock.run();
            return at -> {
                decisionAt = at;
                return eligibleSeats(studentId, start, end, at).stream()
                        .anyMatch(seat -> seat.roomId().equals(roomId) && seat.seatId().equals(seatId))
                        ? Optional.of(policy) : Optional.empty();
            };
        }
    }
}
