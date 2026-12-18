package org.roomreservation.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.platform.AuthenticationPort;
import org.roomreservation.platform.DailyRoomCodeUnavailableException;
import org.roomreservation.platform.InboxPort;
import org.roomreservation.platform.Management;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.ResourceFactsPort.Actor;
import org.roomreservation.platform.ResourceFactsPort.Role;
import org.roomreservation.platform.ResourceFactsPort;
import org.roomreservation.platform.RoomOperations;
import org.roomreservation.roomapplication.RoomApplications.Application;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.seatbooking.BookingReminders;
import org.roomreservation.seatbooking.SeatBookingPort;
import org.roomreservation.workflow.DemoClock;
import org.roomreservation.workflow.ManagementWorkflow;
import org.roomreservation.workflow.OperationsWorkflow;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/demo")
@Profile("web-demo")
class WebDemoController {
    private static final String ACTOR = "demo-actor";
    private final ManagementWorkflow management;
    private final OperationsWorkflow reports;
    private final RoomOperations operations;
    private final AuthenticationPort authentication;
    private final ResourceFactsPort facts;
    private final SeatBookingPort bookings;
    private final RoomApplications applications;
    private final MaintenancePort repairs;
    private final InboxPort inbox;
    private final DemoClock clock;
    private final BookingReminders reminders;

    WebDemoController(AuthenticationPort authentication, ResourceFactsPort facts, SeatBookingPort bookings,
                      RoomApplications applications, MaintenancePort repairs, InboxPort inbox, DemoClock clock,
                      RoomOperations operations, OperationsWorkflow reports,
                      ManagementWorkflow management, BookingReminders reminders) {
        this.reminders = reminders;
        this.operations = operations;
        this.reports = reports;
        this.management = management;
        this.authentication = authentication;
        this.facts = facts;
        this.bookings = bookings;
        this.applications = applications;
        this.repairs = repairs;
        this.inbox = inbox;
        this.clock = clock;
    }

    @PostMapping("/session")
    Actor signIn(HttpServletRequest request, @RequestBody SignIn body) {
        var user = authentication.authenticate(body.username(), body.password())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "账号或密码不正确"));
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession(true).setAttribute(ACTOR, user.id());
        return user;
    }

    @GetMapping("/session")
    Actor session(HttpServletRequest request) {
        return user(request);
    }

    @DeleteMapping("/session")
    ResponseEntity<Void> signOut(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/catalog")
    Catalogue catalog(HttpServletRequest request) {
        user(request);
        return new Catalogue(facts.rooms(), clock.instant(), facts.schoolZone().getId());
    }

    @PostMapping("/clock")
    Map<String, Instant> advance(HttpServletRequest request, @RequestBody TimeStep step) {
        user(request);
        Instant now = clock.advance(step.minutes());
        reminders.advance(now.minusSeconds(step.minutes() * 60L), now);
        bookings.processNoShows(100);
        return Map.of("now", now);
    }

    @GetMapping("/seats")
    List<SeatBookingPort.Seat> seats(HttpServletRequest request, @RequestParam String start,
                                   @RequestParam String end,
                                   @RequestParam(defaultValue = "false") boolean outlet) {
        return bookings.search(student(request), instant(start), instant(end), outlet);
    }

    @GetMapping("/bookings")
    List<SeatBookingPort.Booking> bookings(HttpServletRequest request) {
        return bookings.history(student(request));
    }

    @PostMapping("/bookings")
    Map<String, String> book(HttpServletRequest request, @RequestBody BookingForm form) {
        return Map.of("id", bookings.create(student(request), form.roomId(), form.seatId(),
                instant(form.start()), instant(form.end())));
    }

    @PostMapping("/bookings/{id}/check-in")
    Map<String, String> checkIn(HttpServletRequest request, @PathVariable String id, @RequestBody Code body) {
        return Map.of("status", bookings.checkIn(student(request), id, required(body.code())));
    }

    @GetMapping("/applications")
    List<Application> applications(HttpServletRequest request, @RequestParam(defaultValue = "false") boolean mine) {
        var actor = user(request);
        var roles = actor.roles();
        boolean room = roles.contains(PlatformFacts.Role.ROOM_ADMIN);
        boolean system = roles.contains(PlatformFacts.Role.SYSTEM_ADMIN);
        if (mine || (!room && !system)) return applications.forApplicant(actor.id());
        var reviews = new ArrayList<Application>();
        if (room) reviews.addAll(pending(actor, State.ROOM_REVIEW));
        if (system) reviews.addAll(pending(actor, State.SYSTEM_REVIEW));
        return reviews;
    }

    private List<Application> pending(Actor actor, State stage) {
        return facts.rooms().stream()
                .filter(room -> stage == State.SYSTEM_REVIEW || facts.canManageRoom(actor.id(), room.id()))
                .flatMap(room -> applications.pendingForRoom(room.id(), actor.id(), stage).stream())
                .toList();
    }

    @GetMapping("/applications/{id}")
    Application application(HttpServletRequest request, @PathVariable UUID id) {
        return applications.get(id, user(request).id());
    }

    @PostMapping("/applications")
    Application apply(HttpServletRequest request, @RequestBody ApplicationForm form) {
        return applications.submit(operation(form.operationId()), user(request).id(),
                new Slot(form.roomId(), instant(form.start()), instant(form.end())), form.purpose());
    }

    @PostMapping("/applications/{id}/review")
    Application review(HttpServletRequest request, @PathVariable UUID id, @RequestBody Review form) {
        return applications.review(id, user(request).id(), form.stage(), decision(form.approve()));
    }

    @PostMapping("/applications/{id}/withdraw")
    Application withdraw(HttpServletRequest request, @PathVariable UUID id) {
        return applications.withdraw(id, user(request).id());
    }

    @GetMapping("/repairs")
    List<MaintenancePort.View> repairs(HttpServletRequest request) {
        var actor = user(request);
        return facts.rooms().stream()
                .flatMap(room -> repairs.visibleInRoom(room.id(), actor.id()).stream()).toList();
    }

    @PostMapping("/repairs")
    MaintenancePort.View report(HttpServletRequest request, @RequestBody RepairForm form) {
        var actor = user(request);
        String room = required(form.roomId());
        var resource = form.seatId() == null || form.seatId().isBlank()
                ? new MaintenancePort.RoomRef(room) : new MaintenancePort.SeatRef(room, form.seatId());
        return repairs.report(operation(form.operationId()), resource, actor.id(), required(form.description()));
    }

    @PostMapping("/repairs/{id}/{action}")
    MaintenancePort.View repairAction(HttpServletRequest request, @PathVariable UUID id,
            @PathVariable String action, @RequestBody RepairAction form) {
        String actor = user(request).id();
        return switch (action) {
            case "assign" -> repairs.assign(id, actor, required(form.technician()));
            case "start" -> repairs.start(id, actor);
            case "progress" -> repairs.progress(id, actor, required(form.detail()));
            case "complete" -> repairs.complete(id, actor, required(form.detail()));
            case "inspect" -> repairs.inspect(id, actor, decision(form.passed()), required(form.detail()));
            case "cancel" -> repairs.cancel(id, actor);
            case "evaluate" -> repairs.evaluate(id, actor, required(form.detail()));
            default -> throw new NoSuchElementException("没有此项工单操作");
        };
    }

    @GetMapping("/inbox")
    List<InboxPort.Message> inbox(HttpServletRequest request) {
        return inbox.forRecipient(user(request).id());
    }

    private Actor user(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(ACTOR) instanceof String actor) {
            return facts.actor(actor).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请重新登录"));
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
    }

    private String student(HttpServletRequest request) {
        Actor actor = user(request);
        if (actor.role() != Role.STUDENT) throw new SecurityException("仅学生可使用个人预约与签到");
        return actor.id();
    }

    private static Instant instant(String value) {
        try {
            return Instant.parse(required(value));
        } catch (java.time.format.DateTimeParseException invalid) {
            throw new IllegalArgumentException("请输入有效的起止时间");
        }
    }

    private static UUID operation(UUID id) {
        if (id == null) throw new IllegalArgumentException("缺少操作编号");
        return id;
    }

    private static boolean decision(Boolean value) {
        if (value == null) throw new IllegalArgumentException("请选择处理结果");
        return value;
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请填写必填项");
        return value.strip();
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ResponseEntity<Map<String, String>> duplicate() {
        return failure(HttpStatus.CONFLICT, "CONFLICT", "编号已存在或变更与现有数据冲突");
    }

    @ExceptionHandler(DailyRoomCodeUnavailableException.class)
    ResponseEntity<Map<String, String>> unavailableCode() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "code", "ROOM_CODE_UNAVAILABLE", "message", "教室编码暂不可用，请联系管理员或稍后重试"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> httpError(ResponseStatusException error) {
        return failure(error.getStatusCode(), "HTTP_" + error.getStatusCode().value(), error.getReason());
    }

    @ExceptionHandler(SeatBookingPort.Rejected.class)
    ResponseEntity<Map<String, String>> rejected(SeatBookingPort.Rejected error) {
        String code = error.getMessage();
        String message = switch (code) {
            case "INVALID_WINDOW" -> "请选择尚未开始、同日整点且符合时长上限的时段";
            case "NOT_ELIGIBLE" -> "此座位或时段不符合当前预约条件";
            case "OCCUPIED" -> "该时段已被占用、限制，或与你的其他预约重叠";
            case "OUTSIDE_WINDOW" -> "当前不在签到窗口内";
            case "INVALID_CODE" -> "教室使用日编码不正确";
            case "CANCELLED" -> "预约已取消";
            default -> "未找到此预约";
        };
        return failure(code.equals("NOT_FOUND") ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT, code, message);
    }

    @ExceptionHandler({IllegalArgumentException.class, SecurityException.class, NoSuchElementException.class,
            IllegalStateException.class})
    ResponseEntity<Map<String, String>> rejected(RuntimeException error) {
        HttpStatus status = switch (error) {
            case SecurityException ignored -> HttpStatus.FORBIDDEN;
            case NoSuchElementException ignored -> HttpStatus.NOT_FOUND;
            case IllegalArgumentException ignored -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.CONFLICT;
        };
        return failure(status, status.name(), error.getMessage() == null ? "请求暂时无法完成" : error.getMessage());
    }

    private static ResponseEntity<Map<String, String>> failure(org.springframework.http.HttpStatusCode status,
                                                               String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }

    record SignIn(String username, String password) {}
    record TimeStep(int minutes) {}
    record Catalogue(List<ResourceFactsPort.Room> rooms, Instant now, String schoolZone) {}
    record BookingForm(String roomId, String seatId, String start, String end) {}
    record Code(String code) {}
    record ApplicationForm(UUID operationId, String roomId, String start, String end, String purpose) {}
    record Review(State stage, Boolean approve) {}
    record RepairForm(UUID operationId, String roomId, String seatId, String description) {}
    record RepairAction(String technician, String detail, Boolean passed) {}

    @GetMapping("/management/codes")
    ResponseEntity<List<RoomOperations.Code>> codes(HttpServletRequest request, @RequestParam String room) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(operations.display(user(request).id(), room));
    }

    @GetMapping("/management/history")
    ResponseEntity<List<RoomOperations.Entry>> history(HttpServletRequest request, @RequestParam String room,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(operations.history(user(request).id(), room, page));
    }

    @GetMapping("/management/bookings")
    ResponseEntity<OperationsWorkflow.Report> report(HttpServletRequest request, @RequestParam String room,
            @RequestParam LocalDate date, @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.report(user(request).id(), room, date, page));
    }

    @GetMapping("/management")
    Management.Snapshot management(HttpServletRequest request) {
        return management.read(user(request).id());
    }

    @PostMapping("/management")
    Management.Snapshot change(HttpServletRequest request, @RequestBody Management.Command command) {
        return management.execute(user(request).id(), command);
    }
}
