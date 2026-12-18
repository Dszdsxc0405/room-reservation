package org.roomreservation.maintenance.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.roomreservation.maintenance.MaintenanceDependencies.*;
import org.roomreservation.maintenance.MaintenancePort.*;
import org.roomreservation.platform.InAppNoticePort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RepairServiceIT {
    private static final Instant NOW = Instant.parse("2026-12-08T01:00:00Z");
    private final String roomId = "m3-it-" + UUID.randomUUID();
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager tx;
    private final Policy policy = mock(Policy.class);
    private final Seats seats = mock(Seats.class);
    private final Applications applications = mock(Applications.class);
    private final Audit audit = mock(Audit.class);
    @Autowired InAppNoticePort notices;
    private RepairService service;
    private boolean dedicatedTestDatabase;

    @BeforeEach
    void setUp() {
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        dedicatedTestDatabase = database != null && (database.equals("rr_ci") || database.endsWith("_test"));
        assertTrue(dedicatedTestDatabase, "dedicated test database required");
        service = at(NOW);
    }

    @AfterEach
    void cleanup() {
        if (!dedicatedTestDatabase) return;
        jdbc.update("DELETE FROM d_in_app_notice WHERE subject_id IN "
                + "(SELECT id::text FROM m3_repair_order WHERE room_id = ?)", roomId);
        jdbc.update("DELETE FROM m3_repair_history WHERE order_id IN (SELECT id FROM m3_repair_order WHERE room_id = ?)", roomId);
        jdbc.update("DELETE FROM m3_repair_order WHERE room_id = ?", roomId);
    }

    @Test
    void reportReplayDoesNotDuplicateEffectsAndSeatDoesNotCancelRoomApplications() {
        var seat = new SeatRef(roomId, "A01");
        var id = UUID.randomUUID();
        var reported = service.report(id, seat, "student", "插座损坏");
        assertEquals(reported, service.report(id, seat, "student", "插座损坏"));
        assertThrows(IllegalStateException.class, () -> service.report(id, seat, "student", "不同内容"));
        assertThrows(IllegalStateException.class, () -> service.report(UUID.randomUUID(), seat, "student", "重复"));
        verify(seats, times(1)).restrict(any());
        verifyNoInteractions(applications);
        assertEquals(new Restrictions(false, java.util.List.of("A01")), service.restrictions(roomId));
        var room = new RoomRef(roomId);
        service.report(UUID.randomUUID(), room, "student", "教室故障");
        verify(applications).cancelFuture(argThat(effect -> effect.resource().equals(room)));
        assertTrue(service.restrictions(roomId).roomBlocked());
        service.cancel(id, "student");
        verify(seats).release(argThat(effect -> effect.workOrderId().equals(id)));
        assertEquals(reported, service.report(id, seat, "student", "插座损坏"));
        verify(seats, times(2)).restrict(any());
        assertEquals(new Restrictions(true, java.util.List.of()), service.restrictions(roomId));
    }

    @Test
    void exceptionDuringRoomCancellationRollsBackTheReport() {
        var id = UUID.randomUUID();
        doThrow(new IllegalStateException("M2 unavailable")).when(applications).cancelFuture(any());
        assertThrows(IllegalStateException.class, () -> service.report(id, new RoomRef(roomId), "student", "故障"));
        assertFalse(service.restrictions(roomId).roomBlocked());
        assertThrows(java.util.NoSuchElementException.class, () -> service.find(id, "student"));
        verifyNoInteractions(audit);
    }

    @Test
    void concurrentDuplicateReportsLeaveOneOrderAndOneRestriction() throws Exception {
        var seat = new SeatRef(roomId, "A01");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> reportAfter(start, seat));
            var second = executor.submit(() -> reportAfter(start, seat));
            start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM m3_repair_order WHERE room_id = ?",
                Integer.class, roomId));
        verify(seats, times(1)).restrict(any());
    }

    private boolean reportAfter(CountDownLatch start, SeatRef seat) throws InterruptedException {
        start.await();
        try {
            service.report(UUID.randomUUID(), seat, "student", "故障");
            return true;
        } catch (IllegalStateException conflict) {
            assertEquals("该资源已有未结束工单", conflict.getMessage());
            return false;
        }
    }

    @Test
    void permissionAndProtectedUseAreCheckedAndOnlyAcceptanceReleases() {
        var resource = new RoomRef(roomId);
        var id = UUID.randomUUID();
        service.report(id, resource, "student", "故障");
        doThrow(new SecurityException()).when(policy).requireAllowed(eq("outsider"), eq(Action.ASSIGN),
                eq(resource), eq("student"), isNull(), eq(NOW));
        assertThrows(SecurityException.class, () -> service.assign(id, "outsider", "tech"));
        service.assign(id, "admin", "tech");
        when(applications.protectedUseEnd(roomId, NOW)).thenReturn(Optional.of(NOW.plusSeconds(60)));
        assertThrows(IllegalStateException.class, () -> service.start(id, "tech"));
        service = at(NOW.plusSeconds(60));
        service.start(id, "tech");
        service.progress(id, "tech", "定位故障");
        service.complete(id, "tech", "已维修");
        service.inspect(id, "admin", false, "仍漏水");
        verify(seats, never()).release(any());
        assertTrue(service.restrictions(roomId).roomBlocked());
        service.assign(id, "admin", "tech");
        service.start(id, "tech");
        service.complete(id, "tech", "已复修");
        service.inspect(id, "admin", true, "复查通过");
        service.evaluate(id, "student", "满意");
        verify(seats, times(1)).release(argThat(effect -> effect.workOrderId().equals(id)));
        assertFalse(service.restrictions(roomId).roomBlocked());
        assertEquals("EVALUATE", service.find(id, "student").history().getLast().action());
    }

    @Test
    void escalationPersistsAndEnqueuesOncePerRound() {
        var id = UUID.randomUUID();
        service.report(id, new SeatRef(roomId, "A01"), "student", "故障");
        service.assign(id, "admin", "tech");
        service.start(id, "tech");
        when(policy.systemAdministrators(any())).thenReturn(java.util.List.of("sysadmin"));
        at(NOW.plusSeconds(72 * 3600 - 1)).escalateDueOrders();
        assertEquals(0, queuedEscalations(id));
        var cutoff = at(NOW.plusSeconds(72 * 3600));
        cutoff.escalateDueOrders();
        cutoff.escalateDueOrders();
        assertEquals(1, queuedEscalations(id));
        assertTrue(cutoff.find(id, "student").escalated());
        assertEquals("tech", cutoff.find(id, "student").technician());
    }

    @Test
    void completingAtDeadlineBeforeScanEscalatesOnceAndResetsForRework() {
        var id = UUID.randomUUID();
        service.report(id, new SeatRef(roomId, "A01"), "student", "故障");
        service.assign(id, "admin", "tech");
        service.start(id, "tech");
        when(policy.systemAdministrators(any())).thenReturn(java.util.List.of("sysadmin"));
        var cutoff = at(NOW.plusSeconds(72 * 3600));
        var completed = cutoff.complete(id, "tech", "刚刚完成");
        assertTrue(completed.escalated());
        assertEquals("COMPLETE", completed.history().getLast().action());
        cutoff.escalateDueOrders();
        assertEquals(1, queuedEscalations(id));
        cutoff.inspect(id, "admin", false, "仍需返修");
        cutoff.assign(id, "admin", "tech");
        assertFalse(cutoff.start(id, "tech").escalated());
        assertFalse(cutoff.complete(id, "tech", "已处理").escalated());
        assertEquals(1, queuedEscalations(id));
    }

    private int queuedEscalations(UUID id) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM d_in_app_notice WHERE subject_id = ?
                AND event_type = 'REPAIR_OVERDUE' AND recipient_id = 'sysadmin'
                """, Integer.class, id.toString());
    }

    private RepairService at(Instant time) {
        return new RepairService(new RepairStore(jdbc), new TransactionTemplate(tx), policy, seats, applications,
                audit, notices, Clock.fixed(time, ZoneOffset.UTC));
    }
}
