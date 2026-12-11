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
import java.util.List;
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
        jdbc.update("DELETE FROM m1_seat_restriction WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_seat_coord_lock WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m1_room_coord_lock WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m2_application_event WHERE application_id IN (SELECT id FROM m2_application WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m2_application WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m2_invalidation WHERE room_id = ?", room);
        jdbc.update("DELETE FROM m3_repair_history WHERE order_id IN (SELECT id FROM m3_repair_order WHERE room_id = ?)", room);
        jdbc.update("DELETE FROM m3_repair_order WHERE room_id = ?", room);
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
        var seats = call("GET", "/api/seats?start=" + at(fromHour) + "&end=" + at(toHour), student, null, 200);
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
