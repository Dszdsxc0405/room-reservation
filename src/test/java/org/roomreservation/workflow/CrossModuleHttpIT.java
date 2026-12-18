package org.roomreservation.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Integrated M1/M2/M3/D behaviour driven only through the HTTP API, the way the Web client and the
 * final demo use it. Each test registers its own D room so runs never collide with seed or other data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "room-reservation.m2.expiry-delay-ms=86400000", "room-reservation.m1.no-show-delay-ms=86400000"})
@ActiveProfiles("seed")
class CrossModuleHttpIT {
    private static final ZoneId SCHOOL = ZoneId.of("Asia/Shanghai");
    private static final String PASSWORD = "demo123";

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private final String room = "it-" + UUID.randomUUID().toString().substring(0, 8);
    private final List<String> operations = new ArrayList<>();
    private final String deputy = room + "-admin";
    private final LocalDate tomorrow = LocalDate.now(SCHOOL).plusDays(1);

    @BeforeEach
    void registerRoom() {
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        assertTrue(database.equals("rr_ci") || database.endsWith("_test"), "dedicated test database required");
        jdbc.update("INSERT INTO d_room (room_id, code, name, department, opens_at, closes_at) "
                + "VALUES (?, ?, 'IT room', NULL, '08:00', '22:00')", room, room);
        for (String seat : List.of("S1", "S2", "S3")) {
            jdbc.update("INSERT INTO d_seat (room_id, seat_id, code, power_outlet) VALUES (?, ?, ?, ?)",
                    room, seat, room + "-" + seat, seat.equals("S1"));
        }
        jdbc.update("INSERT INTO d_room_grant (user_id, room_id, role) VALUES ('roomadmin', ?, 'ROOM_ADMIN'), "
                + "('tech', ?, 'TECHNICIAN')", room, room);
    }

    @AfterEach
    void removeRoom() {
        String notices = """
                SELECT notice_id FROM d_in_app_notice WHERE subject_id IN (
                  SELECT booking_id FROM m1_booking WHERE room_id = ?
                  UNION SELECT id::text FROM m2_application WHERE room_id = ?
                  UNION SELECT id::text FROM m3_repair_order WHERE room_id = ?)""";
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            // Keep the delivery worker from recreating inbox or attempt rows during cleanup.
            jdbc.queryForList(notices + " ORDER BY notice_id FOR UPDATE", Long.class, room, room, room);
            jdbc.update("DELETE FROM d_in_app_inbox WHERE notice_id IN (" + notices + ")", room, room, room);
            jdbc.update("DELETE FROM d_in_app_notice_attempt WHERE notice_id IN (" + notices + ")", room, room, room);
            jdbc.update("DELETE FROM d_in_app_notice WHERE notice_id IN (" + notices + ")", room, room, room);
        });
        jdbc.update("DELETE FROM d_audit_log WHERE subject_id IN (SELECT id::text FROM m3_repair_order WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m1_no_show_violation WHERE booking_id IN (SELECT booking_id FROM m1_booking WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m1_booking WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_management_source WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_seat_restriction WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_seat_coord_lock WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_room_coord_lock WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m2_application_event WHERE application_id IN (SELECT id FROM m2_application WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m2_application WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m2_invalidation WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m3_repair_history WHERE order_id IN (SELECT id FROM m3_repair_order WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m3_repair_order WHERE room_id = ?", room);
        jdbc.update("DELETE FROM d_management_plan WHERE room_id = ?", room);
        for (String id : operations) {
            jdbc.update("DELETE FROM d_audit_log WHERE module = 'D' AND subject_id = ?", id);
            jdbc.update("DELETE FROM d_management_operation WHERE operation_id = ?", id);
        }
        jdbc.update("DELETE FROM d_daily_room_code WHERE room_id = ?", room);
        removeResources();
        jdbc.update("DELETE FROM d_user_role WHERE user_id = ?", deputy);
        jdbc.update("DELETE FROM d_user WHERE user_id = ?", deputy);
    }

    private void removeResources() {
        jdbc.update("DELETE FROM d_room_grant WHERE room_id = ?", room);
        jdbc.update("DELETE FROM d_seat WHERE room_id = ?", room);
        jdbc.update("DELETE FROM d_room WHERE room_id = ?", room);
    }

    @Test
    void requestsNeedAValidSignIn() throws Exception {
        assertEquals(401, http.send(HttpRequest.newBuilder(uri("/api/me")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        var wrong = HttpRequest.newBuilder(uri("/api/me")).header("Authorization", basic("student1", "nope")).GET().build();
        assertEquals(401, http.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode());
        var me = call("GET", "/api/me", "student1", null, 200);
        assertEquals("STUDENT", text(me.get("kind")));
    }

    /** BP-07 AC-20/21/22 with BP-01 AC-04 and BP-06 AC-19: M3 → M1 and M3 → M2, then release. */
    @Test
    void roomRepairCancelsBookingsRevokesApplicationsAndAcceptanceReleasesOnlyItsSource() throws Exception {
        String booking = book("student1", "S1", 10, 12, 201);
        String application = text(submitApplication("teacher", 14, 16, 201).get("id"));

        var order = call("POST", "/api/repairs", "student1",
                "{\"roomId\":\"" + room + "\",\"description\":\"整间教室停电\"}", 201);
        String orderId = text(order.get("id"));
        assertEquals("REPORTED", text(order.get("state")));

        // M1: the booking is cancelled with the repair as its source and without a violation.
        assertEquals("CANCELLED", bookingStatus(booking));
        assertEquals("M3_REPAIR", jdbc.queryForObject(
                "SELECT cancel_source_type FROM m1_booking WHERE booking_id = ?", String.class, booking));
        assertEquals(0, count("SELECT count(*) FROM m1_no_show_violation WHERE booking_id = ?", booking));
        assertEquals(1, count("SELECT count(*) FROM m1_seat_restriction WHERE room_id = ? AND source_type = "
                + "'M3_REPAIR' AND source_id = ? AND released_at IS NULL", room, orderId));
        // M2: the pending application is revoked in the same transaction.
        assertEquals("REVOKED", text(call("GET", "/api/room-applications/" + application, "teacher", null, 200).get("state")));
        // D: both affected users get a queued in-app notice.
        assertEquals(1, count("SELECT count(*) FROM d_in_app_notice WHERE subject_id = ? AND recipient_id = 'student1'", booking));
        assertEquals(1, count("SELECT count(*) FROM d_in_app_notice WHERE subject_id = ? AND recipient_id = 'teacher'", application));

        // While under repair the room accepts neither seat bookings nor whole-room applications.
        assertTrue(roomSeats("student2", 15, 16).isEmpty());
        book("student2", "S2", 15, 16, 409);
        submitApplication("teacher", 17, 18, 400);

        call("POST", "/api/repairs/" + orderId + "/assign", "student1", "{\"technician\":\"tech\"}", 403);
        call("POST", "/api/repairs/" + orderId + "/assign", "roomadmin", "{\"technician\":\"tech\"}", 200);
        call("POST", "/api/repairs/" + orderId + "/start", "tech", null, 200);
        call("POST", "/api/repairs/" + orderId + "/complete", "tech", "{\"detail\":\"已更换空开\"}", 200);
        // Completion alone keeps the restriction until acceptance (BP-07 AC-22).
        book("student2", "S2", 15, 16, 409);
        var accepted = call("POST", "/api/repairs/" + orderId + "/inspect", "roomadmin",
                "{\"passed\":true,\"detail\":\"验收通过\"}", 200);
        assertEquals("ACCEPTED", text(accepted.get("state")));

        assertEquals(0, count("SELECT count(*) FROM m1_seat_restriction WHERE room_id = ? AND released_at IS NULL", room));
        // Released sources do not restore what they cancelled (BP-01 AC-28).
        assertEquals("CANCELLED", bookingStatus(booking));
        book("student2", "S2", 15, 16, 201);
        assertTrue(count("SELECT count(*) FROM d_audit_log WHERE module = 'M3' AND subject_id = ?", orderId) >= 5);
    }

    /** BP-06 AC-18/29: final approval restricts the room in M1 and cancels overlapping future bookings. */
    @Test
    void finalApprovalRestrictsSeatsThenALaterRoomRepairCancelsTheApproval() throws Exception {
        String overlapping = book("student1", "S1", 10, 12, 201);
        String outside = book("student2", "S2", 14, 15, 201);
        String id = text(submitApplication("teacher", 9, 13, 201).get("id"));

        call("POST", "/api/room-applications/" + id + "/review", "student2",
                "{\"stage\":\"ROOM_REVIEW\",\"approve\":true}", 403);
        assertEquals("SYSTEM_REVIEW", text(call("POST", "/api/room-applications/" + id + "/review", "roomadmin",
                "{\"stage\":\"ROOM_REVIEW\",\"approve\":true}", 200).get("state")));
        // Pending applications do not occupy seats (BP-06 AC-17).
        assertEquals("ACTIVE", bookingStatus(overlapping));
        assertEquals("APPROVED", text(call("POST", "/api/room-applications/" + id + "/review", "sysadmin",
                "{\"stage\":\"SYSTEM_REVIEW\",\"approve\":true}", 200).get("state")));

        assertEquals("CANCELLED", bookingStatus(overlapping));
        assertEquals("ROOM_APPROVAL", jdbc.queryForObject(
                "SELECT cancel_reason FROM m1_booking WHERE booking_id = ?", String.class, overlapping));
        assertEquals("ACTIVE", bookingStatus(outside));
        assertEquals(1, count("SELECT count(*) FROM m1_seat_restriction WHERE room_id = ? AND source_type = "
                + "'M2_APPROVAL' AND source_id = ? AND released_at IS NULL", room, id));
        assertTrue(roomSeats("student1", 10, 11).isEmpty());
        book("student1", "S3", 10, 11, 409);

        // A later room repair cancels the future approval and M2 releases only its own source.
        call("POST", "/api/repairs", "student1", "{\"roomId\":\"" + room + "\",\"description\":\"漏水\"}", 201);
        assertEquals("CANCELLED", text(call("GET", "/api/room-applications/" + id, "teacher", null, 200).get("state")));
        assertEquals(0, count("SELECT count(*) FROM m1_seat_restriction WHERE room_id = ? AND source_type = "
                + "'M2_APPROVAL' AND released_at IS NULL", room));
        assertEquals(1, count("SELECT count(*) FROM m1_seat_restriction WHERE room_id = ? AND source_type = "
                + "'M3_REPAIR' AND released_at IS NULL", room));
    }

    /** BP-07 AC-21 for one seat, and BP-06 AC-17 unavailable-seat hints for reviewers. */
    @Test
    void seatRepairHidesOnlyThatSeatAndIsShownOnApplications() throws Exception {
        String onSeat = book("student1", "S2", 10, 11, 201);
        String other = book("student2", "S3", 10, 11, 201);
        var order = call("POST", "/api/repairs", "student1",
                "{\"roomId\":\"" + room + "\",\"seatId\":\"S2\",\"description\":\"插座损坏\"}", 201);

        assertEquals("CANCELLED", bookingStatus(onSeat));
        assertEquals("ACTIVE", bookingStatus(other));
        var seats = roomSeats("student1", 12, 13);
        assertFalse(seats.contains("S2"));
        assertTrue(seats.contains("S1"));

        var status = call("GET", "/api/rooms/" + room + "/repair-status", "student1", null, 200);
        assertFalse(status.get("roomBlocked").asBoolean());
        var application = submitApplication("teacher", 15, 17, 201);
        assertEquals("[\"S2\"]", application.get("unavailableSeats").toString());

        // Only the reporter may withdraw before repair starts; the seat then becomes bookable again.
        String orderId = text(order.get("id"));
        call("POST", "/api/repairs/" + orderId + "/cancel", "student2", null, 403);
        call("POST", "/api/repairs/" + orderId + "/cancel", "student1", null, 200);
        assertTrue(roomSeats("student1", 12, 13).contains("S2"));
        assertNull(jdbc.queryForObject("SELECT checked_in_at FROM m1_booking WHERE booking_id = ?", Instant.class, onSeat));
    }

    /** AC-11/13: registration and outlet edits must change student search and eligibility. */
    @Test
    void registrationAndOutletChangesReachSeatSearch() throws Exception {
        removeResources();
        manage("sysadmin", "CREATE_ROOM", Map.of("roomId", room, "code", room, "name", "自习室",
                "opensAt", "08:00", "closesAt", "22:00", "userId", "sysadmin"), 403);
        call("GET", "/api/management", "student1", null, 403);
        manage("sysadmin", "CREATE_ROOM", Map.of("roomId", room, "code", room, "name", "自习室",
                "department", "cs", "opensAt", "08:00", "closesAt", "22:00", "userId", "roomadmin"), 200);
        var seat = Map.of("roomId", room, "seatId", "A", "code", room + "-A", "powerOutlet", false);
        manage("roomadmin", "CREATE_SEAT", seat, 200);
        manage("roomadmin", "CREATE_SEAT", Map.of("roomId", room, "seatId", "B", "code", room + "-A",
                "powerOutlet", true), 409);
        assertEquals(List.of("A"), roomSeats("student1", 10, 11));
        assertTrue(roomSeats("student2", 10, 11).isEmpty());
        book("student2", "A", 10, 11, 403);
        assertTrue(roomSeats("student1", 10, 11, true).isEmpty());
        manage("roomadmin", "UPDATE_SEAT", Map.of("roomId", room, "seatId", "A", "code", room + "-A",
                "powerOutlet", true), 200);
        assertEquals(List.of("A"), roomSeats("student1", 10, 11, true));
    }

    /** AC-16: a handover changes who may review the already pending application. */
    @Test
    void grantHandoverProtectsTheLastAdministratorAndRechecksExistingWork() throws Exception {
        jdbc.update("INSERT INTO d_user(user_id, display_name, kind, password_hash) "
                + "SELECT ?, 'Deputy', 'STAFF', password_hash FROM d_user WHERE user_id = 'teacher'", deputy);
        var former = Map.of("roomId", room, "userId", "roomadmin", "role", "ROOM_ADMIN");
        var next = Map.of("roomId", room, "userId", deputy, "role", "ROOM_ADMIN");
        String application = text(submitApplication("teacher", 12, 13, 201).get("id"));
        manage("sysadmin", "REVOKE_ROOM", former, 409);
        manage("sysadmin", "GRANT_ROLE", Map.of("userId", "sysadmin", "role", "ROOM_ADMIN"), 403);
        manage("sysadmin", "GRANT_ROLE", Map.of("userId", deputy, "role", "ROOM_ADMIN"), 200);
        manage("roomadmin", "GRANT_ROOM", next, 403);
        manage(deputy, "CLOSE", Map.of("roomId", room), 403);
        manage("sysadmin", "GRANT_ROOM", next, 200);
        manage("sysadmin", "REVOKE_ROOM", former, 200);
        review(application, "roomadmin", "ROOM_REVIEW", 403);
        assertEquals("SYSTEM_REVIEW", review(application, deputy, "ROOM_REVIEW", 200));
    }

    /** AC-15: reducing either limit preserves committed uses but rejects new overlong requests. */
    @Test
    void lowerLimitsApplyToNewRequestsAndPendingFinalReviews() throws Exception {
        JsonNode policy = call("GET", "/api/management", "sysadmin", null, 200).get("policy");
        String approved = approve(8, 16);
        String booking = book("student1", "S1", 16, 20, 201);
        String pending = text(submitApplication("teacher", 16, 22, 201).get("id"));
        review(pending, "roomadmin", "ROOM_REVIEW", 200);
        var limits = Map.of("personalMaxHours", 3, "roomMaxHours", 4);
        manage("roomadmin", "LIMITS", limits, 403);
        try {
            manage("sysadmin", "LIMITS", limits, 200);
            assertEquals("ACTIVE", bookingStatus(booking));
            assertEquals("APPROVED", applicationState(approved));
            book("student2", "S2", 16, 20, 400);
            book("student2", "S2", 16, 19, 201);
            submitApplication("teacher", 16, 22, 400);
            review(pending, "sysadmin", "SYSTEM_REVIEW", 400);
            assertEquals("SYSTEM_REVIEW", applicationState(pending));
        } finally {
            manage("sysadmin", "LIMITS", Map.of("personalMaxHours", policy.get("personalMaxHours").asInt(),
                    "roomMaxHours", policy.get("roomMaxHours").asInt()), 200);
        }
    }

    /** AC-36: commit the M1/M2 effects once at save time, and never revive them on withdrawal. */
    @Test
    void shortenedHoursCancelOnlyConflictsAndReplayWithoutDuplicateNotices() throws Exception {
        String earlier = book("student1", "S1", 9, 10, 201);
        String booking = book("student1", "S2", 17, 18, 201);
        String approved = approve(14, 16);
        String pending = text(submitApplication("teacher", 19, 20, 201).get("id"));
        String body = command("HOURS", Map.of("roomId", room, "effectiveAt", at(12).toString(),
                "opensAt", "08:00", "closesAt", "14:00"));
        call("POST", "/api/management", "roomadmin", body, 200);
        var replay = call("POST", "/api/management", "roomadmin", body, 200);
        call("POST", "/api/management", "roomadmin", body.replace("14:00", "15:00"), 409);
        assertEquals("ACTIVE", bookingStatus(earlier));
        assertEquals("CANCELLED", bookingStatus(booking));
        assertEquals("CANCELLED", applicationState(approved));
        assertEquals("REVOKED", applicationState(pending));
        assertEquals(0, count("SELECT count(*) FROM m1_no_show_violation WHERE booking_id = ?", booking));
        assertEquals(1, count("SELECT count(*) FROM d_in_app_notice WHERE subject_id = ?", booking));
        assertTrue(roomSeats("student2", 17, 18).isEmpty());
        assertFalse(roomSeats("student2", 13, 14).isEmpty());
        submitApplication("teacher", 19, 20, 400);
        List<String> plans = new ArrayList<>();
        for (var plan : replay.get("plans")) {
            if (room.equals(text(plan.get("roomId")))) plans.add(text(plan.get("id")));
        }
        assertEquals(1, plans.size());
        manage("roomadmin", "CANCEL_PLAN", Map.of("roomId", room, "planId", plans.getFirst()), 200);
        assertEquals("CANCELLED", bookingStatus(booking));
        assertEquals("CANCELLED", applicationState(approved));
        assertEquals("REVOKED", applicationState(pending));
        book("student1", "S2", 17, 18, 201);
        book("student2", "S1", 14, 16, 201);
    }

    @Test
    void immediateClosurePreservesStartedUseAndCheckInWindow() throws Exception {
        jdbc.update("""
                INSERT INTO m1_booking (booking_id, student_id, room_id, seat_id, starts_at, ends_at,
                                        use_local_date, created_at, checked_in_at)
                SELECT ? || seat, ? || seat, ?, seat, now() - interval '1 minute', now() + interval '59 minutes',
                       (now() AT TIME ZONE 'Asia/Shanghai')::date, now() - interval '1 hour',
                       CASE WHEN seat = 'S1' THEN now() END
                FROM (VALUES ('S1'), ('S2')) AS fixture(seat)
                """, room, room, room);
        String future = book("student1", "S3", 10, 11, 201);
        manage("roomadmin", "CLOSE", Map.of("roomId", room), 200);
        assertEquals("ACTIVE", bookingStatus(room + "S1"));
        assertEquals("ACTIVE", bookingStatus(room + "S2"));
        assertEquals("CANCELLED", bookingStatus(future));
        assertTrue(roomSeats("student1", 10, 11).isEmpty());
        manage("roomadmin", "RESTORE", Map.of("roomId", room), 200);
        assertEquals("CANCELLED", bookingStatus(future));
        book("student1", "S3", 10, 11, 201);
    }

    @Test
    void scheduledSeatRetirementLeavesOtherSeatsAndRoomApplicationsIntact() throws Exception {
        String before = book("student1", "S1", 9, 10, 201);
        String after = book("student1", "S1", 13, 14, 201);
        String other = book("student2", "S2", 13, 14, 201);
        String approved = approve(15, 16);
        String pending = text(submitApplication("teacher", 16, 17, 201).get("id"));
        manage("roomadmin", "RETIRE_SEAT", Map.of("roomId", room, "seatId", "S1",
                "effectiveAt", at(12).toString()), 200);
        assertEquals("ACTIVE", bookingStatus(before));
        assertEquals("ACTIVE", bookingStatus(other));
        assertEquals("CANCELLED", bookingStatus(after));
        assertTrue(roomSeats("student1", 11, 12).contains("S1"));
        assertFalse(roomSeats("student1", 12, 13).contains("S1"));
        assertEquals("APPROVED", applicationState(approved));
        assertEquals("ROOM_REVIEW", applicationState(pending));
        var detail = call("GET", "/api/room-applications/" + pending, "teacher", null, 200);
        assertEquals("[\"S1\"]", detail.get("unavailableSeats").toString());
    }

    @Test
    void restoringRoomRequiresCoverageAndRetiredSeatsCannotBeReported() throws Exception {
        var grant = Map.of("userId", "roomadmin", "roomId", room, "role", "ROOM_ADMIN");
        manage("roomadmin", "CLOSE", Map.of("roomId", room), 200);
        manage("sysadmin", "REVOKE_ROOM", grant, 200);
        manage("sysadmin", "RESTORE", Map.of("roomId", room), 409);
        manage("sysadmin", "GRANT_ROOM", grant, 200);
        manage("roomadmin", "RESTORE", Map.of("roomId", room), 200);
        manage("roomadmin", "RETIRE_SEAT", Map.of("roomId", room, "seatId", "S1"), 200);
        call("POST", "/api/repairs", "student1",
                json.writeValueAsString(Map.of("roomId", room, "seatId", "S1", "description", "插座损坏")), 400);
        assertFalse(call("GET", "/api/rooms/" + room, "student1", null, 200)
                .get("seats").get(0).get("active").asBoolean());
    }

    @Test
    void defaultApiUsesThePublishedCodeAndShowsOnlyOwnViolationTime() throws Exception {
        String url = "/api/management/codes?room=" + room;
        String code = text(call("GET", url, "roomadmin", null, 200).get(0).get("value"));
        jdbc.update("""
                INSERT INTO m1_booking (booking_id,student_id,room_id,seat_id,starts_at,ends_at,use_local_date,
                    created_at,status,cancel_reason,cancelled_at)
                SELECT ? || seat,'student1',?,seat,now() - interval '1 minute',now() + interval '59 minutes',
                    (now() AT TIME ZONE 'Asia/Shanghai')::date,now() - interval '1 hour',
                    CASE WHEN seat='S1' THEN 'ACTIVE' ELSE 'CANCELLED' END,
                    CASE WHEN seat='S2' THEN 'NO_SHOW' END, CASE WHEN seat='S2' THEN now() END
                FROM (VALUES ('S1'),('S2')) AS fixture(seat)
                """, room, room);
        jdbc.update("INSERT INTO m1_no_show_violation VALUES (?,now())", room + "S2");
        var check = call("POST", "/api/bookings/" + room + "S1/check-in", "student1",
                json.writeValueAsString(Map.of("code", code)), 200);
        assertEquals("CHECKED_IN", text(check.get("result")));
        var mine = call("GET", "/api/bookings", "student1", null, 200);
        boolean found = false;
        for (var row : mine) {
            if ((room + "S2").equals(text(row.get("bookingId")))) found = !row.get("violationAt").isNull();
        }
        assertTrue(found);
        assertFalse(call("GET", "/api/bookings", "student2", null, 200).toString().contains(room + "S2"));
    }

    @Test
    void suspensionAndRestorationRespectHalfOpenIntervalsAndWithdrawal() throws Exception {
        manage("roomadmin", "SUSPEND_SEAT", Map.of("roomId", room, "seatId", "S1",
                "effectiveAt", at(10).toString()), 200);
        manage("roomadmin", "RESTORE_SEAT", Map.of("roomId", room, "seatId", "S1",
                "effectiveAt", at(12).toString()), 200);
        String restore = operations.getLast();
        assertFalse(roomSeats("student1", 9, 11).contains("S1"));
        assertTrue(roomSeats("student1", 9, 10).contains("S1"));
        String after = book("student1", "S1", 12, 13, 201);
        manage("roomadmin", "CANCEL_PLAN", Map.of("roomId", room, "planId", restore), 200);
        assertEquals("CANCELLED", bookingStatus(after));
        assertEquals("SEAT_SUSPENSION", jdbc.queryForObject(
                "SELECT cancel_reason FROM m1_booking WHERE booking_id=?", String.class, after));
    }

    @Test
    void retirementPreservesPagedStatisticsAndRechecksRoomPermission() throws Exception {
        String url = "/api/management/bookings?room=" + room + "&date=" + tomorrow + "&page=1";
        call("GET", "/api/management/codes?room=" + room, "student1", null, 403);
        call("GET", "/api/management/codes?room=" + room, "roomadmin", null, 200);
        jdbc.update("""
                INSERT INTO m1_booking (booking_id,student_id,room_id,seat_id,starts_at,ends_at,
                    use_local_date,created_at,status,cancel_reason,cancelled_at)
                SELECT ? || n,'student1',?,'S1',?,?,?,now(),'CANCELLED','REPAIR',now()
                FROM generate_series(1,50) n
                """, room, room, java.sql.Timestamp.from(at(9)), java.sql.Timestamp.from(at(10)), tomorrow);
        book("student1", "S2", 12, 13, 201);
        manage("roomadmin", "RETIRE_ROOM", Map.of("roomId", room), 200);
        manage("roomadmin", "RESTORE", Map.of("roomId", room), 409);
        assertTrue(roomSeats("student1", 13, 14).isEmpty());
        var result = call("GET", url, "roomadmin", null, 200);
        assertEquals(51, result.get("total").asInt());
        assertEquals(51, result.get("cancelled").asInt());
        assertTrue(result.get("checkInRate").isNull());
        assertEquals(1, result.get("rows").size());
        String history = "/api/management/history?room=" + room;
        assertEquals(1, call("GET", history, "roomadmin", null, 200).size());
        manage("sysadmin", "REVOKE_ROOM", Map.of("roomId", room, "userId", "roomadmin", "role", "ROOM_ADMIN"), 200);
        call("GET", url, "roomadmin", null, 403);
        call("GET", history, "roomadmin", null, 403);
        call("GET", url, "sysadmin", null, 200);
    }

    private String command(String action, Map<String, ?> fields) {
        String id = UUID.randomUUID().toString();
        operations.add(id);
        var body = new HashMap<String, Object>(fields);
        body.put("operationId", id);
        body.put("action", action);
        return json.writeValueAsString(body);
    }

    private void manage(String actor, String action, Map<String, ?> fields, int expected) throws Exception {
        call("POST", "/api/management", actor, command(action, fields), expected);
    }

    private String approve(int from, int to) throws Exception {
        String id = text(submitApplication("teacher", from, to, 201).get("id"));
        review(id, "roomadmin", "ROOM_REVIEW", 200);
        assertEquals("APPROVED", review(id, "sysadmin", "SYSTEM_REVIEW", 200));
        return id;
    }

    private String review(String id, String actor, String stage, int expected) throws Exception {
        var result = call("POST", "/api/room-applications/" + id + "/review", actor,
                json.writeValueAsString(Map.of("stage", stage, "approve", true)), expected);
        return text(result.get("state"));
    }

    private String applicationState(String id) throws Exception {
        return text(call("GET", "/api/room-applications/" + id, "teacher", null, 200).get("state"));
    }

    private String book(String student, String seat, int fromHour, int toHour, int expected) throws Exception {
        var body = "{\"roomId\":\"" + room + "\",\"seatId\":\"" + seat + "\",\"start\":\"" + at(fromHour)
                + "\",\"end\":\"" + at(toHour) + "\"}";
        var result = call("POST", "/api/bookings", student, body, expected);
        return expected == 201 ? text(result.get("bookingId")) : null;
    }

    private JsonNode submitApplication(String applicant, int fromHour, int toHour, int expected) throws Exception {
        return call("POST", "/api/room-applications", applicant, "{\"roomId\":\"" + room + "\",\"start\":\""
                + at(fromHour) + "\",\"end\":\"" + at(toHour) + "\",\"purpose\":\"班级研讨\"}", expected);
    }

    private List<String> roomSeats(String student, int fromHour, int toHour) throws Exception {
        return roomSeats(student, fromHour, toHour, false);
    }

    private List<String> roomSeats(String student, int fromHour, int toHour, boolean outlet) throws Exception {
        var seats = call("GET", "/api/seats?start=" + at(fromHour) + "&end=" + at(toHour)
                + "&outlet=" + outlet, student, null, 200);
        var found = new ArrayList<String>();
        for (JsonNode seat : seats) {
            if (room.equals(text(seat.get("roomId")))) found.add(text(seat.get("seatId")));
        }
        return found;
    }

    private String bookingStatus(String bookingId) {
        return jdbc.queryForObject("SELECT status FROM m1_booking WHERE booking_id = ?", String.class, bookingId);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private JsonNode call(String method, String path, String user, String body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).header("Authorization", basic(user, PASSWORD))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(expected, response.statusCode(), method + " " + path + " -> " + response.body());
        String text = response.body();
        JsonNode node = text == null || text.isBlank() ? null : json.readTree(text);
        if (expected < 300) assertNotNull(node);
        return node;
    }

    private Instant at(int hour) {
        return tomorrow.atTime(LocalTime.of(hour, 0)).atZone(SCHOOL).toInstant();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull()) return null;
        String raw = node.toString();
        return raw.startsWith("\"") ? raw.substring(1, raw.length() - 1) : raw;
    }
}
