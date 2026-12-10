package org.roomreservation.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplications.Application;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M2 whole-room applications and two-level review (BP-06). */
@RestController
@RequestMapping("/api/room-applications")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class RoomApplicationController {
    /** The client may supply the ID so a retried submission is idempotent. */
    record SubmitRequest(UUID id, String roomId, Instant start, Instant end, String purpose) {}

    record ReviewRequest(State stage, boolean approve) {}

    private final RoomApplications applications;

    RoomApplicationController(RoomApplications applications) {
        this.applications = applications;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Application submit(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestBody SubmitRequest body) {
        UUID id = body.id() == null ? UUID.randomUUID() : body.id();
        return applications.submit(id, user, new Slot(body.roomId(), body.start(), body.end()), body.purpose());
    }

    @GetMapping("/{id}")
    Application get(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id) {
        return applications.get(id, user);
    }

    @GetMapping
    List<Application> pending(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestParam String roomId,
                              @RequestParam State stage) {
        return applications.pendingForRoom(roomId, user, stage);
    }

    @PostMapping("/{id}/review")
    Application review(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                       @RequestBody ReviewRequest body) {
        return applications.review(id, user, body.stage(), body.approve());
    }

    @PostMapping("/{id}/withdraw")
    Application withdraw(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id) {
        return applications.withdraw(id, user);
    }
}
