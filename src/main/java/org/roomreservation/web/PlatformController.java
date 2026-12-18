package org.roomreservation.web;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import org.roomreservation.platform.Management;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.RoomOperations;
import org.roomreservation.platform.UserAccounts;
import org.roomreservation.workflow.ManagementWorkflow;
import org.roomreservation.workflow.OperationsWorkflow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** D reads: current user, rooms and seats, and the in-app inbox. */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class PlatformController {
    record RoomView(PlatformFacts.Room room, List<PlatformFacts.Seat> seats) {}

    private final ManagementWorkflow management;
    private final OperationsWorkflow reports;
    private final RoomOperations operations;
    private final PlatformFacts platform;
    private final UserAccounts accounts;

    PlatformController(PlatformFacts platform, UserAccounts accounts, RoomOperations operations, OperationsWorkflow reports,
                      ManagementWorkflow management) {
        this.operations = operations;
        this.reports = reports;
        this.management = management;
        this.platform = platform;
        this.accounts = accounts;
    }

    @GetMapping("/me")
    PlatformFacts.Actor me(@RequestAttribute(BasicAuthFilter.USER) String user) {
        return platform.actor(user).orElseThrow(NoSuchElementException::new);
    }

    @GetMapping("/rooms")
    List<RoomView> rooms() {
        return platform.rooms().stream().map(room -> current(room)).toList();
    }

    @GetMapping("/rooms/{roomId}")
    RoomView room(@PathVariable String roomId) {
        var room = platform.room(roomId).orElseThrow(NoSuchElementException::new);
        return current(room);
    }

    private RoomView current(PlatformFacts.Room room) {
        var now = java.time.Instant.now();
        return new RoomView(platform.schedule(room, now), platform.seatsAt(room.roomId(), now));
    }

    @GetMapping("/notices")
    List<UserAccounts.InboxMessage> notices(@RequestAttribute(BasicAuthFilter.USER) String user,
                                            @RequestParam(defaultValue = "50") int limit) {
        return accounts.inbox(user, limit);
    }

    @GetMapping("/management/codes")
    ResponseEntity<List<RoomOperations.Code>> codes(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestParam String room) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(operations.display(user, room));
    }

    @GetMapping("/management/history")
    ResponseEntity<List<RoomOperations.Entry>> history(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestParam String room,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(operations.history(user, room, page));
    }

    @GetMapping("/management/bookings")
    ResponseEntity<OperationsWorkflow.Report> report(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestParam String room,
            @RequestParam LocalDate date, @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.report(user, room, date, page));
    }

    @GetMapping("/management")
    Management.Snapshot management(@RequestAttribute(BasicAuthFilter.USER) String user) {
        return management.read(user);
    }

    @PostMapping("/management")
    Management.Snapshot change(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestBody Management.Command command) {
        return management.execute(user, command);
    }
}
