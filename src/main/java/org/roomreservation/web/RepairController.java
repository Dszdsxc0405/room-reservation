package org.roomreservation.web;

import java.util.UUID;
import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.maintenance.MaintenancePort.Resource;
import org.roomreservation.maintenance.MaintenancePort.RoomRef;
import org.roomreservation.maintenance.MaintenancePort.SeatRef;
import org.roomreservation.maintenance.MaintenancePort.View;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M3 repair reports, dispatch, repair and acceptance (BP-07). */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class RepairController {
    /** A null seat reports the whole room; the operation ID makes a retried report idempotent. */
    record ReportRequest(UUID operationId, String roomId, String seatId, String description) {}

    record AssignRequest(String technician) {}

    record DetailRequest(String detail) {}

    record InspectRequest(boolean passed, String detail) {}

    record EvaluateRequest(String feedback) {}

    private final MaintenancePort repairs;

    RepairController(MaintenancePort repairs) {
        this.repairs = repairs;
    }

    @PostMapping("/repairs")
    @ResponseStatus(HttpStatus.CREATED)
    View report(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestBody ReportRequest body) {
        Resource resource = body.seatId() == null || body.seatId().isBlank()
                ? new RoomRef(body.roomId()) : new SeatRef(body.roomId(), body.seatId());
        UUID operation = body.operationId() == null ? UUID.randomUUID() : body.operationId();
        return repairs.report(operation, resource, user, body.description());
    }

    @GetMapping("/repairs/{id}")
    View find(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id) {
        return repairs.find(id, user);
    }

    @GetMapping("/rooms/{roomId}/repair-status")
    MaintenancePort.Restrictions status(@PathVariable String roomId) {
        return repairs.restrictions(roomId);
    }

    @PostMapping("/repairs/{id}/assign")
    View assign(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                @RequestBody AssignRequest body) {
        return repairs.assign(id, user, body.technician());
    }

    @PostMapping("/repairs/{id}/start")
    View start(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id) {
        return repairs.start(id, user);
    }

    @PostMapping("/repairs/{id}/progress")
    View progress(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                  @RequestBody DetailRequest body) {
        return repairs.progress(id, user, body.detail());
    }

    @PostMapping("/repairs/{id}/complete")
    View complete(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                  @RequestBody DetailRequest body) {
        return repairs.complete(id, user, body.detail());
    }

    @PostMapping("/repairs/{id}/inspect")
    View inspect(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                 @RequestBody InspectRequest body) {
        return repairs.inspect(id, user, body.passed(), body.detail());
    }

    @PostMapping("/repairs/{id}/cancel")
    View cancel(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id) {
        return repairs.cancel(id, user);
    }

    @PostMapping("/repairs/{id}/evaluate")
    View evaluate(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable UUID id,
                  @RequestBody EvaluateRequest body) {
        return repairs.evaluate(id, user, body.feedback());
    }
}
