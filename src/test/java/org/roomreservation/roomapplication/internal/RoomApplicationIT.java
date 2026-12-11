package org.roomreservation.roomapplication.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.roomreservation.roomapplication.RoomApplications.State.*;

import java.time.*;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplications.*;
import org.roomreservation.roomapplication.RoomApplicationDependencies.*;
import org.roomreservation.seatbooking.internal.application.SeatAvailabilityFacts;
import org.roomreservation.seatbooking.internal.application.SeatBookingWindow;
import org.roomreservation.seatbooking.internal.persistence.BookingCoordinationLocks;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "room-reservation.m2.enabled=true", "room-reservation.m2.expiry-delay-ms=86400000"
})
@ActiveProfiles("m2-demo")
class RoomApplicationIT {
    private static final ZoneId SCHOOL = ZoneId.of("Asia/Shanghai");
    private static final String STUDENT = "demo-student";
    private static final String ROOM_ADMIN = "demo-room-admin";
    private static final String SYSTEM_ADMIN = "demo-system-admin";

    @Autowired private RoomApplications applications;
    @Autowired private ApplicationStore store;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Policy policy;
    @Autowired private Repairs repairs;
    @Autowired private Seats demoSeats;
    @Autowired private InAppNoticePort notices;
    @Autowired private PlatformTransactionManager transactions;

    private final HashSet<UUID> ids = new HashSet<>();
    private final HashSet<UUID> operations = new HashSet<>();
    private final AdjustableClock clock = new AdjustableClock();
    private RoomApplicationService service;
    private boolean failRestriction;
    private boolean finalAuthorized = true;
    private int maxHours = 8;

    @BeforeEach
    void createControlledService() {
        var currentPolicy = new Policy() {
            @Override
            public Eligibility eligibility(String applicant, Slot slot) {
                var facts = policy.eligibility(applicant, slot);
                return new Eligibility(facts.kind(), facts.applicantDepartment(), facts.roomExists(),
                        facts.roomDepartment(), facts.open(), maxHours, facts.retiredSeats());
            }

            @Override
            public boolean canReview(String reviewer, String roomId, State stage) {
                return (stage != SYSTEM_REVIEW || finalAuthorized) && policy.canReview(reviewer, roomId, stage);
            }
        };
        var seats = new Seats() {
            @Override public void lockRoom(String roomId) { demoSeats.lockRoom(roomId); }
            @Override public void release(SeatChange change) { demoSeats.release(change); }

            @Override
            public void restrict(SeatChange change) {
                demoSeats.restrict(change);
                if (failRestriction) throw new IllegalStateException("Simulated seat adapter failure");
            }
        };
        service = new RoomApplicationService(store, currentPolicy, repairs, seats, notices, clock);
    }

    @AfterEach
    void cleanRows() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            for (UUID id : ids) {
                // The delivery worker takes the same row lock before writing inbox and attempt rows.
                var noticeIds = jdbc.queryForList("""
                        SELECT notice_id FROM d_in_app_notice
                        WHERE subject_type = 'ROOM_APPLICATION' AND subject_id = ?
                        ORDER BY notice_id FOR UPDATE
                        """, Long.class, id.toString());
                for (long noticeId : noticeIds) {
                    jdbc.update("DELETE FROM d_in_app_notice_attempt WHERE notice_id = ?", noticeId);
                    jdbc.update("DELETE FROM d_in_app_inbox WHERE notice_id = ?", noticeId);
                    jdbc.update("DELETE FROM d_in_app_notice WHERE notice_id = ?", noticeId);
                }
                jdbc.update("DELETE FROM m2_application_event WHERE application_id = ?", id);
                jdbc.update("DELETE FROM m2_application WHERE id = ?", id);
            }
            for (UUID id : operations) jdbc.update("DELETE FROM m2_invalidation WHERE operation_id = ?", id);
        });
    }

    @Test
    void demoSpringBeanPersistsBothReviewsAndEnqueuesNotice() {
        UUID id = id();
        Instant start = LocalDate.now(SCHOOL).plusDays(1).atTime(10, 0).atZone(SCHOOL).toInstant();
        var slot = new Slot("demo-seat-repair", start, start.plus(Duration.ofHours(2)));
        var app = applications.submit(id, STUDENT, slot, "学习讨论");
        assertEquals(ROOM_REVIEW, app.state());
        assertEquals(List.of("demo-seat-01"), app.unavailableSeats());
        assertEquals(List.of(id), applications.pendingForRoom(slot.roomId(), ROOM_ADMIN, ROOM_REVIEW)
                .stream().filter(item -> item.id().equals(id)).map(Application::id).toList());
        assertThrows(SecurityException.class, () -> applications.review(id, SYSTEM_ADMIN, ROOM_REVIEW, true));
        assertEquals(SYSTEM_REVIEW, applications.review(id, ROOM_ADMIN, ROOM_REVIEW, true).state());
        assertEquals(APPROVED, applications.review(id, SYSTEM_ADMIN, SYSTEM_REVIEW, true).state());
        assertEquals(APPROVED, applications.review(id, SYSTEM_ADMIN, SYSTEM_REVIEW, true).state());
        assertEquals(1, noticeCount(id, "APPROVED"));
        assertThrows(IllegalStateException.class, () -> applications.withdraw(id, STUDENT));
    }

    @Test
    void pendingQueuesShowUnavailableSeatsAtBothReviewStages() {
        UUID id = id();
        Instant start = LocalDate.now(SCHOOL).plusDays(1).atTime(10, 0).atZone(SCHOOL).toInstant();
        var slot = new Slot("demo-seat-repair", start, start.plus(Duration.ofHours(2)));
        applications.submit(id, STUDENT, slot, "学习讨论");

        var roomPending = applications.pendingForRoom(slot.roomId(), ROOM_ADMIN, ROOM_REVIEW).stream()
                .filter(item -> item.id().equals(id)).findFirst().orElseThrow();
        assertEquals(List.of("demo-seat-01"), roomPending.unavailableSeats());

        applications.review(id, ROOM_ADMIN, ROOM_REVIEW, true);
        var systemPending = applications.pendingForRoom(slot.roomId(), SYSTEM_ADMIN, SYSTEM_REVIEW).stream()
                .filter(item -> item.id().equals(id)).findFirst().orElseThrow();
        assertEquals(List.of("demo-seat-01"), systemPending.unavailableSeats());
    }

    @Test
    void rejectsIneligibleOrInvalidSubmissionsAndRechecksCurrentPolicy() {
        var slot = slot("demo-dept");
        assertThrows(SecurityException.class, () -> tx(() -> service.submit(id(), "demo-other-student", slot, "用途")));
        assertThrows(IllegalArgumentException.class, () -> submit(slot("demo-repair")));
        assertThrows(IllegalArgumentException.class, () -> submit(new Slot(slot.roomId(),
                slot.start().plusSeconds(1), slot.end())));
        assertThrows(IllegalArgumentException.class, () -> submit(new Slot(slot.roomId(),
                slot.start().plus(Duration.ofDays(1)), slot.end().plus(Duration.ofDays(1)))));
        UUID id = submit(slot).id();
        firstReview(id);
        finalAuthorized = false;
        assertThrows(SecurityException.class, () -> finalReview(id));
        finalAuthorized = true;
        maxHours = 1;
        assertThrows(IllegalArgumentException.class, () -> finalReview(id));
        assertEquals(SYSTEM_REVIEW, tx(() -> service.get(id, STUDENT)).state());
    }

    @Test
    void eachStageHasItsOwnDeadlineAndUseStartAlsoExpiresTheApplication() {
        var app = submit(slot("demo-campus"));
        clock.at = app.deadline().minusSeconds(1);
        var next = firstReview(app.id());
        assertEquals(app.slot().start(), next.deadline());
        clock.at = app.deadline();
        assertEquals(SYSTEM_REVIEW, tx(() -> service.get(app.id(), STUDENT)).state());
        clock.at = app.slot().start();
        assertEquals("USE_STARTED", finalReview(app.id()).reason());
        assertEquals(1, noticeCount(app.id(), "EXPIRED"));

        clock.reset();
        var unreviewed = submit(slot("demo-campus"));
        clock.at = unreviewed.deadline();
        tx(() -> { service.expire(unreviewed.id()); return null; });
        assertEquals("REVIEW_TIMEOUT", firstReview(unreviewed.id()).reason());
        assertEquals(1, noticeCount(unreviewed.id(), "EXPIRED"));
    }

    @Test
    void withdrawsBeforeFinalApprovalWithOwnershipAndLeavesNoApproval() {
        var app = submit(slot("demo-campus"));
        firstReview(app.id());
        assertThrows(SecurityException.class, () -> tx(() -> service.withdraw(app.id(), "demo-staff")));
        assertEquals(WITHDRAWN, tx(() -> service.withdraw(app.id(), STUDENT)).state());
        assertEquals(WITHDRAWN, tx(() -> service.withdraw(app.id(), STUDENT)).state());
        assertThrows(IllegalStateException.class, () -> finalReview(app.id()));
        assertFalse(store.overlapsApproval(app.slot()));
    }

    @Test
    void concurrentFinalApprovalsAllowOnlyOneOverlappingWinner() throws Exception {
        var slot = slot("demo-campus");
        UUID first = submit(slot).id();
        UUID second = submit(slot).id();
        firstReview(first);
        firstReview(second);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> finalReview(first));
            var b = executor.submit(() -> finalReview(second));
            var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(1, results.stream().filter(app -> app.state() == APPROVED).count());
            var rejected = results.stream().filter(app -> app.state() == REJECTED).findFirst().orElseThrow();
            assertEquals("APPROVAL_OVERLAP", rejected.reason());
            assertEquals(REJECTED, finalReview(rejected.id()).state());
            assertEquals(1, noticeCount(rejected.id(), "REJECTED"));
        }
    }

    @Test
    void finalApprovalWaitsForConcurrentM1BookingInTheSameRoom() throws Exception {
        var slot = slot("demo-campus");
        var id = submit(slot).id();
        firstReview(id);
        String student = UUID.randomUUID().toString();
        var bookingHasLock = new CountDownLatch(1);
        var finishBooking = new CountDownLatch(1);
        var approvalStarted = new CountDownLatch(1);
        var facts = new SeatAvailabilityFacts() {
            @Override public Policy policyForStudent(String studentId, Instant at) {
                return new Policy(SCHOOL, 4);
            }

            @Override public List<Seat> eligibleSeats(String studentId, Instant start, Instant end, Instant at) {
                return List.of(new Seat(slot.roomId(), "integration-seat", false));
            }

            @Override
            public LockedSeatFacts lockSeatFacts(String studentId, String roomId, String seatId,
                                                Instant start, Instant end) {
                bookingHasLock.countDown();
                await(finishBooking);
                return at -> Optional.of(policyForStudent(studentId, at));
            }
        };
        var bookings = new JdbcSeatBookings(jdbc, transactions, new BookingCoordinationLocks(jdbc), facts, clock);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var booking = executor.submit(() -> bookings.create(student, slot.roomId(), "integration-seat",
                    new SeatBookingWindow(slot.start(), slot.end())));
            try {
                await(bookingHasLock);
                var approval = executor.submit(() -> {
                    approvalStarted.countDown();
                    return finalReview(id);
                });
                await(approvalStarted);
                assertThrows(TimeoutException.class, () -> approval.get(300, TimeUnit.MILLISECONDS));
                finishBooking.countDown();
                assertNotNull(booking.get(10, TimeUnit.SECONDS));
                assertEquals(APPROVED, approval.get(10, TimeUnit.SECONDS).state());
            } finally {
                finishBooking.countDown();
            }
        } finally {
            jdbc.update("DELETE FROM m1_booking WHERE student_id = ?", student);
            jdbc.update("DELETE FROM m1_student_coord_lock WHERE student_id = ?", student);
        }
    }

    @Test
    void failingSeatAdapterRollsBackAndDisruptionRetryReusesTheOriginalResult() {
        var slot = slot("demo-campus");
        UUID id = submit(slot).id();
        firstReview(id);
        failRestriction = true;
        assertThrows(IllegalStateException.class, () -> finalReview(id));
        assertEquals(SYSTEM_REVIEW, tx(() -> service.get(id, STUDENT)).state());
        assertEquals(0, noticeCount(id, "APPROVED"));
        failRestriction = false;
        assertEquals(APPROVED, finalReview(id).state());

        UUID pending = submit(slot).id();
        UUID operation = UUID.randomUUID();
        operations.add(operation);
        var command = new Invalidation(operation, slot, Disruption.ROOM_REPAIR, ROOM_ADMIN);
        var changed = tx(() -> service.invalidate(command));
        assertEquals(2, changed.size());
        assertEquals(CANCELLED, tx(() -> service.get(id, STUDENT)).state());
        assertEquals(REVOKED, tx(() -> service.get(pending, STUDENT)).state());
        UUID submittedLater = submit(slot).id();
        assertEquals(changed, tx(() -> service.invalidate(command)));
        assertEquals(ROOM_REVIEW, tx(() -> service.get(submittedLater, STUDENT)).state());
        assertEquals(1, noticeCount(id, "CANCELLED"));
    }

    @Test
    void immediateOpeningChangePreservesCurrentUseAndCancelsLaterApproval() {
        var current = slot("demo-campus");
        var future = new Slot(current.roomId(), current.end(), current.end().plus(Duration.ofHours(2)));
        UUID currentId = submit(current).id();
        UUID futureId = submit(future).id();
        firstReview(currentId);
        firstReview(futureId);
        assertEquals(APPROVED, finalReview(currentId).state());
        assertEquals(APPROVED, finalReview(futureId).state());

        clock.at = current.start().plusSeconds(60);
        var closure = new Slot(current.roomId(), clock.at, future.end());
        UUID operation = UUID.randomUUID();
        operations.add(operation);
        var command = new Invalidation(operation, closure, Disruption.OPENING_CHANGE, SYSTEM_ADMIN);
        assertEquals(List.of(futureId), tx(() -> service.invalidate(command)));
        assertEquals(APPROVED, tx(() -> service.get(currentId, STUDENT)).state());
        assertEquals(current.end(), tx(() -> service.activeUntil(current.roomId())).orElseThrow());
        assertEquals(CANCELLED, tx(() -> service.get(futureId, STUDENT)).state());
    }

    private UUID id() {
        var id = UUID.randomUUID();
        ids.add(id);
        return id;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "Concurrent operation did not reach its checkpoint");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    private Slot slot(String room) {
        return new Slot(room, Instant.parse("2099-01-04T02:00:00Z"), Instant.parse("2099-01-04T04:00:00Z"));
    }

    private Application submit(Slot slot) {
        return tx(() -> service.submit(id(), STUDENT, slot, "课程讨论"));
    }

    private Application firstReview(UUID id) {
        return tx(() -> service.review(id, ROOM_ADMIN, ROOM_REVIEW, true));
    }

    private Application finalReview(UUID id) {
        return tx(() -> service.review(id, SYSTEM_ADMIN, SYSTEM_REVIEW, true));
    }

    private <T> T tx(Supplier<T> action) {
        return new TransactionTemplate(transactions).execute(status -> action.get());
    }

    private int noticeCount(UUID id, String type) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM d_in_app_notice
                WHERE subject_type = 'ROOM_APPLICATION' AND subject_id = ? AND event_type = ?
                """, Integer.class, id.toString(), type);
    }

    private static final class AdjustableClock extends Clock {
        private Instant at = Instant.parse("2099-01-01T00:00:00Z");

        void reset() { at = Instant.parse("2099-01-01T00:00:00Z"); }
        @Override public Instant instant() { return at; }
        @Override public ZoneId getZone() { return SCHOOL; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(at, zone); }
    }
}
