package org.roomreservation.roomapplication.internal;

import static org.roomreservation.roomapplication.RoomApplications.State.*;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.stream.Stream;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.roomapplication.RoomApplications;
import org.roomreservation.roomapplication.RoomApplicationDependencies.*;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class RoomApplicationService implements RoomApplications {
    private static final String SYSTEM = "m2-system";

    private final ApplicationStore store;
    private final Policy policy;
    private final Repairs repairs;
    private final Seats seats;
    private final InAppNoticePort notices;
    private final Clock clock;

    RoomApplicationService(ApplicationStore store, Policy policy, Repairs repairs, Seats seats,
                           InAppNoticePort notices, Clock clock) {
        this.store = store;
        this.policy = policy;
        this.repairs = repairs;
        this.seats = seats;
        this.notices = notices;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Application submit(UUID id, String applicant, Slot slot, String purpose) {
        Objects.requireNonNull(id, "id");
        requireActor(applicant);
        if (purpose == null || purpose.isBlank()) throw new IllegalArgumentException("Purpose is required");
        String description = purpose.strip();
        seats.lockRoom(slot.roomId());
        var existing = store.find(id);
        if (existing.isPresent()) return submitted(existing.get(), applicant, slot, description);

        Eligibility eligibility = policy.eligibility(applicant, slot);
        RepairStatus repair = repairs.status(slot);
        Instant now = now();
        validateSlot(slot, now);
        requireAvailable(slot, eligibility, repair);
        var created = new Application(id, applicant, slot, description, ROOM_REVIEW,
                deadline(slot, now), null, unavailable(eligibility, repair));
        if (store.insert(created, now)) return created;
        return submitted(store.find(id).orElseThrow(), applicant, slot, description);
    }

    @Override
    @Transactional
    public Application get(UUID id, String actor) {
        requireActor(actor);
        var app = lock(id);
        if (!app.applicant().equals(actor)
                && !policy.canReview(actor, app.slot().roomId(), ROOM_REVIEW)
                && !policy.canReview(actor, app.slot().roomId(), SYSTEM_REVIEW)) {
            throw new SecurityException("Cannot view this application");
        }
        return withUnavailableSeats(expireIfDue(app, now()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Application> forApplicant(String applicant) {
        requireActor(applicant);
        return store.forApplicant(applicant).stream().map(this::withUnavailableSeats).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Application> pendingForRoom(String roomId, String reviewer, State stage) {
        requireActor(reviewer);
        if (stage == null || !stage.pending()) throw new IllegalArgumentException("Expected a review stage");
        if (!policy.canReview(reviewer, roomId, stage)) {
            throw new SecurityException("Reviewer has no current permission for this stage");
        }
        return store.pending(roomId, stage, now()).stream()
                .map(this::withUnavailableSeats)
                .toList();
    }

    @Override
    @Transactional
    public Application review(UUID id, String reviewer, State expectedStage, boolean approve) {
        requireActor(reviewer);
        if (expectedStage == null || !expectedStage.pending()) {
            throw new IllegalArgumentException("Expected a review stage");
        }
        var app = lock(id);
        if (!policy.canReview(reviewer, app.slot().roomId(), expectedStage)) {
            throw new SecurityException("Reviewer has no current permission for this stage");
        }
        Instant now = now();
        app = expireIfDue(app, now);
        if (app.state() == EXPIRED) return app;
        if (app.state() != expectedStage) {
            if (store.reviewed(id, expectedStage, reviewer, approve)) return withUnavailableSeats(app);
            throw new IllegalStateException("Application is no longer at the requested stage");
        }
        if (!approve) return transition(app, REJECTED, reviewer, "REVIEW_REJECTED", now, null, null);
        if (expectedStage == ROOM_REVIEW) {
            return withUnavailableSeats(transition(app, SYSTEM_REVIEW, reviewer, "REVIEW_APPROVED", now,
                    deadline(app.slot(), now), null));
        }
        return approveFinal(app, reviewer);
    }

    private Application approveFinal(Application app, String reviewer) {
        var slot = app.slot();
        if (store.overlapsApproval(slot)) {
            Instant now = now();
            app = expireIfDue(app, now);
            if (app.state() == EXPIRED) return app;
            return transition(app, REJECTED, reviewer, "APPROVAL_OVERLAP", now, null, null);
        }
        Eligibility eligibility = policy.eligibility(app.applicant(), slot);
        RepairStatus repair = repairs.status(slot);
        Instant now = now();
        app = expireIfDue(app, now);
        if (app.state() == EXPIRED) return app;
        requireAvailable(slot, eligibility, repair);
        seats.restrict(new SeatChange(app.id(), "restrict-seats", app.id(), slot, reviewer, "APPROVED", now));
        return view(transition(app, APPROVED, reviewer, "REVIEW_APPROVED", now, null, null),
                unavailable(eligibility, repair));
    }

    @Override
    @Transactional
    public Application withdraw(UUID id, String applicant) {
        requireActor(applicant);
        var app = lock(id);
        if (!app.applicant().equals(applicant)) throw new SecurityException("Only the applicant may withdraw");
        Instant now = now();
        app = expireIfDue(app, now);
        if (app.state() == EXPIRED || app.state() == WITHDRAWN) return app;
        if (!app.state().pending()) throw new IllegalStateException("Only pending applications can be withdrawn");
        return transition(app, WITHDRAWN, applicant, "APPLICANT_WITHDRAWAL", now, null, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> invalidate(Invalidation command) {
        Objects.requireNonNull(command.operationId(), "operationId");
        Objects.requireNonNull(command.reason(), "reason");
        requireActor(command.actor());
        seats.lockRoom(command.affected().roomId());
        if (!store.beginInvalidation(command)) return store.invalidationResult(command);

        Instant now = now();
        for (var app : store.affected(command.affected(), now)) {
            if (expireIfDue(app, now).state() == EXPIRED) continue;
            invalidateApplication(app, command.actor(), command.reason().name(), now, command.operationId());
        }
        return store.invalidationResult(command);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyManagementChange(String operationId, String roomId, String seatId, Instant effectiveAt,
                                      Instant now, String actorId, boolean temporarySeat, BiPredicate<Instant, Instant> conflicts) {
        requireActor(actorId);
        // M2 also receives repair commands; namespace D plan IDs in its UUID operation ledger.
        UUID id = UUID.nameUUIDFromBytes(("D_PLAN:" + operationId).getBytes(StandardCharsets.UTF_8));
        String reason = seatId == null ? Disruption.OPENING_CHANGE.name()
                : (temporarySeat ? "SEAT_SUSPENSION:" : "SEAT_RETIREMENT:") + seatId;
        if (!store.beginManagementChange(id, roomId, effectiveAt, actorId, reason)) return;
        for (var app : store.managementCandidates(roomId, effectiveAt, now, seatId != null)) {
            if (!conflicts.test(app.slot().start(), app.slot().end())) continue;
            if (expireIfDue(app, now).state() == EXPIRED) continue;
            if (seatId == null) {
                invalidateApplication(app, actorId, reason, now, id);
            } else {
                notices.enqueue(new NoticeEvent(operationId, "m2-seat-" + app.id(),
                        temporarySeat ? "SEAT_SUSPENDED" : "SEAT_RETIRED",
                        "ROOM_APPLICATION", app.id().toString(), app.applicant(),
                        "整室申请保留，座位 " + seatId + " 在申请时段内不可用。", now));
            }
        }
    }

    private void invalidateApplication(Application app, String actor, String reason, Instant now, UUID operation) {
        transition(app, app.state() == APPROVED ? CANCELLED : REVOKED, actor, reason, now, null, operation);
        if (app.state() == APPROVED) {
            seats.release(new SeatChange(operation, "release-" + app.id(), app.id(),
                    app.slot(), actor, reason, now));
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Instant> activeUntil(String roomId) {
        seats.lockRoom(roomId);
        return store.activeUntil(roomId, now());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<Instant> activeUntilUnderRoomLock(String roomId, Instant at) {
        return store.activeUntil(roomId, at);
    }

    @Transactional
    public void expire(UUID id) {
        expireIfDue(lock(id), now());
    }

    private Application lock(UUID id) {
        var snapshot = store.find(id).orElseThrow(NoSuchElementException::new);
        seats.lockRoom(snapshot.slot().roomId());
        return store.find(id).orElseThrow(NoSuchElementException::new);
    }

    private Application expireIfDue(Application app, Instant now) {
        if (!app.state().pending() || now.isBefore(app.deadline())) return app;
        String reason = app.deadline().equals(app.slot().start()) ? "USE_STARTED" : "REVIEW_TIMEOUT";
        return transition(app, EXPIRED, SYSTEM, reason, now, null, null);
    }

    private Application submitted(Application app, String applicant, Slot slot, String purpose) {
        if (!app.applicant().equals(applicant) || !app.slot().equals(slot) || !app.purpose().equals(purpose)) {
            throw new IllegalArgumentException("Application ID already used with a different submission");
        }
        return withUnavailableSeats(expireIfDue(app, now()));
    }

    private Application transition(Application app, State next, String actor, String reason,
                                   Instant now, Instant deadline, UUID invalidation) {
        store.transition(app, next, actor, reason, now, deadline, invalidation);
        UUID operation = invalidation == null ? app.id() : invalidation;
        String content = switch (next) {
            case SYSTEM_REVIEW -> "整室申请初审通过，等待终审。";
            case APPROVED -> "整室申请终审通过。";
            case REJECTED -> reason.equals("APPROVAL_OVERLAP")
                    ? "整室申请被驳回，所选时段已有其他整室安排。" : "整室申请被驳回。";
            case EXPIRED -> reason.equals("USE_STARTED")
                    ? "整室申请在使用开始时仍待审，已自动撤销。" : "整室申请审批超时，已自动撤销。";
            case REVOKED, CANCELLED -> reason.equals("ROOM_REPAIR")
                    ? "整室申请因教室报修取消。" : "整室申请因开放时间变更取消。";
            default -> null;
        };
        if (content != null) {
            notices.enqueue(new NoticeEvent(operation.toString(), "m2-" + app.state(), next.name(),
                    "ROOM_APPLICATION", app.id().toString(), app.applicant(), content, now));
        }
        return new Application(app.id(), app.applicant(), app.slot(), app.purpose(), next, deadline, reason, List.of());
    }

    private Application withUnavailableSeats(Application app) {
        if (!app.state().pending() && app.state() != APPROVED) return app;
        return view(app, unavailable(policy.eligibility(app.applicant(), app.slot()), repairs.status(app.slot())));
    }

    private static Application view(Application app, List<String> unavailable) {
        return new Application(app.id(), app.applicant(), app.slot(), app.purpose(), app.state(),
                app.deadline(), app.reason(), unavailable);
    }

    private static List<String> unavailable(Eligibility eligibility, RepairStatus repair) {
        return Stream.concat(eligibility.retiredSeats().stream(), repair.unavailableSeats().stream())
                .distinct().sorted().toList();
    }

    private static void requireAvailable(Slot slot, Eligibility policy, RepairStatus repair) {
        boolean eligible = switch (policy.kind()) {
            case STAFF -> true;
            case STUDENT -> policy.roomDepartment() == null
                    || policy.roomDepartment().equals(policy.applicantDepartment());
            case OTHER -> false;
        };
        if (!eligible || !policy.roomExists()) throw new SecurityException("Applicant is ineligible for this room");
        if (!policy.open() || repair.roomBlocked()
                || Duration.between(slot.start(), slot.end()).compareTo(Duration.ofHours(policy.maxHours())) > 0) {
            throw new IllegalArgumentException("Room is unavailable or the time exceeds the room application limit");
        }
    }

    private void validateSlot(Slot slot, Instant now) {
        ZonedDateTime start = slot.start().atZone(clock.getZone());
        ZonedDateTime end = slot.end().atZone(clock.getZone());
        if (!slot.start().isAfter(now) || !start.toLocalDate().equals(end.toLocalDate())
                || !start.equals(start.truncatedTo(ChronoUnit.HOURS))
                || !end.equals(end.truncatedTo(ChronoUnit.HOURS))
                || start.toLocalDate().isAfter(now.atZone(clock.getZone()).toLocalDate().plusDays(3))) {
            throw new IllegalArgumentException("Choose future whole hours on one local day within the next three days");
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant deadline(Slot slot, Instant now) {
        Instant limit = now.plus(Duration.ofHours(48));
        return slot.start().isBefore(limit) ? slot.start() : limit;
    }

    private static void requireActor(String actor) {
        if (actor == null || actor.isBlank()) throw new SecurityException("Authenticated actor is required");
    }
}
