package org.roomreservation.maintenance.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import org.roomreservation.maintenance.MaintenanceDependencies.*;
import org.roomreservation.maintenance.MaintenancePort;
import org.roomreservation.maintenance.internal.domain.RepairOrder;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class RepairService implements MaintenancePort {
    private static final Logger LOG = LoggerFactory.getLogger(RepairService.class);
    private final RepairStore store;
    private final TransactionTemplate transactions;
    private final Policy policy;
    private final Seats seats;
    private final Applications applications;
    private final Audit audit;
    private final InAppNoticePort notices;
    private final Clock clock;

    RepairService(RepairStore store, TransactionTemplate transactions, Policy policy, Seats seats,
                  Applications applications, Audit audit, InAppNoticePort notices, Clock clock) {
        this.store = store;
        this.transactions = transactions;
        this.policy = policy;
        this.seats = seats;
        this.applications = applications;
        this.audit = audit;
        this.notices = notices;
        this.clock = clock;
    }

    @Override
    public View report(UUID operationId, Resource resource, String actor, String description) {
        Objects.requireNonNull(operationId);
        MaintenancePort.requireText(actor);
        MaintenancePort.requireText(description);
        return transactions.execute(tx -> {
            seats.lock(resource);
            Instant at = clock.instant();
            policy.requireAllowed(actor, Action.REPORT, resource, actor, null, at);
            var existing = store.find(operationId, true);
            if (existing.isPresent()) return replay(existing.get(), resource, actor, description);
            var order = RepairOrder.report(operationId, domain(resource), actor, description, at);
            if (!store.insert(order)) {
                return store.find(operationId, true).map(prior -> replay(prior, resource, actor, description))
                        .orElseThrow(() -> new IllegalStateException("该资源已有未结束工单"));
            }
            var effect = effect(order, actor, at, "REPORT");
            seats.restrict(effect);
            if (resource instanceof RoomRef) applications.cancelFuture(effect);
            append(order, "REPORT", actor, "", at);
            return view(order);
        });
    }

    private View replay(RepairOrder order, Resource resource, String actor, String description) {
        if (!order.resource().equals(domain(resource)) || !order.reporterId().equals(actor)
                || !order.description().equals(description)) {
            throw new IllegalStateException("报修操作编号与原请求不一致");
        }
        return new View(order.id(), resource, RepairOrder.State.REPORTED.name(), actor, description,
                null, order.reportedAt(), null, 0, false,
                java.util.List.of(new Event("REPORT", actor, "", order.reportedAt())));
    }

    @Override
    public View find(UUID id, String actor) {
        return transactions.execute(tx -> {
            var order = require(id, false);
            policy.requireAllowed(actor, Action.VIEW, resource(order), order.reporterId(), technician(order),
                    clock.instant());
            return view(order);
        });
    }

    @Override
    public List<View> visibleInRoom(String roomId, String actor) {
        return transactions.execute(tx -> {
            var visible = new ArrayList<View>();
            for (UUID id : store.idsInRoom(roomId)) {
                var order = require(id, false);
                try {
                    policy.requireAllowed(actor, Action.VIEW, resource(order), order.reporterId(),
                            technician(order), clock.instant());
                } catch (SecurityException denied) {
                    continue;
                }
                visible.add(view(order));
            }
            return List.copyOf(visible);
        });
    }

    @Override
    public Restrictions restrictions(String roomId) { return store.restrictions(roomId); }

    @Override
    public View assign(UUID id, String administrator, String technician) {
        MaintenancePort.requireText(technician);
        return mutate(id, administrator, Action.ASSIGN, technician, (order, at) -> {
            policy.requireTechnician(technician, order.resource().roomId(), at);
            return order.assign(new RepairOrder.Assignment(administrator, technician, at));
        });
    }

    @Override
    public View start(UUID id, String technician) {
        return mutate(id, technician, Action.START, "", (order, at) -> {
            var individual = seats.protectedUseEnd(resource(order), at);
            var room = applications.protectedUseEnd(order.resource().roomId(), at);
            var protectedEnd = java.util.stream.Stream.concat(individual.stream(), room.stream())
                    .max(Instant::compareTo).orElse(null);
            return order.start(technician, at, protectedEnd);
        });
    }

    @Override
    public View progress(UUID id, String technician, String detail) {
        MaintenancePort.requireText(detail);
        return mutate(id, technician, Action.PROGRESS, detail, (order, at) -> {
            if (order.state() != RepairOrder.State.REPAIRING || !technician.equals(technician(order))) {
                throw new IllegalStateException("仅当前维修员可追加维修进度");
            }
            return order;
        });
    }

    @Override
    public View complete(UUID id, String technician, String detail) {
        MaintenancePort.requireText(detail);
        return mutate(id, technician, Action.COMPLETE, detail, (order, at) -> order.complete(technician));
    }

    @Override
    public View inspect(UUID id, String administrator, boolean passed, String detail) {
        MaintenancePort.requireText(detail);
        return mutate(id, administrator, Action.INSPECT, detail, (order, at) -> {
            var next = order.inspect(passed);
            if (passed) seats.release(effect(order, administrator, at, "ACCEPTED"));
            return next;
        });
    }

    @Override
    public View cancel(UUID id, String reporter) {
        return mutate(id, reporter, Action.CANCEL, "", (order, at) -> {
            var next = order.cancel(reporter);
            seats.release(effect(order, reporter, at, "CANCELLED"));
            return next;
        });
    }

    @Override
    public View evaluate(UUID id, String reporter, String feedback) {
        MaintenancePort.requireText(feedback);
        return mutate(id, reporter, Action.EVALUATE, feedback, (order, at) -> {
            order.requireReporterForEvaluation(reporter);
            return order;
        });
    }

    void escalateDueOrders() {
        for (UUID id : store.due(clock.instant().minus(Duration.ofHours(72)))) {
            try {
                transactions.executeWithoutResult(tx -> escalate(id));
            } catch (RuntimeException failure) {
                LOG.warn("M3 升级工单 {} 失败，下次扫描将重试", id, failure);
            }
        }
    }

    private void escalate(UUID id) {
        var snapshot = require(id, false);
        seats.lock(resource(snapshot));
        Instant at = clock.instant();
        var recipients = policy.systemAdministrators(at).stream().distinct().toList();
        escalateLocked(require(id, true), clock.instant(), recipients);
    }

    private RepairOrder escalateLocked(RepairOrder order, Instant at, List<String> recipients) {
        var next = order.escalateIfDue(at);
        if (next == order) return order;
        UUID id = order.id();
        if (recipients.isEmpty()) throw new IllegalStateException("没有配置可接收升级通知的系统管理员");
        store.update(next);
        append(next, "ESCALATE", "SYSTEM", "", at);
        for (String recipient : recipients) {
            notices.enqueue(new NoticeEvent(id.toString(), "m3-escalation-" + next.round(),
                    "REPAIR_OVERDUE", "REPAIR_ORDER", id.toString(), recipient,
                    "报修工单维修满 72 小时仍未完工。", at));
        }
        return next;
    }

    private View mutate(UUID id, String actor, Action action, String detail,
                        BiFunction<RepairOrder, Instant, RepairOrder> transition) {
        MaintenancePort.requireText(actor);
        return transactions.execute(tx -> {
            var snapshot = require(id, false);
            var resource = resource(snapshot);
            seats.lock(resource);
            Instant at = clock.instant();
            // Check D before acquiring the source row lock. All M3 user writes share the resource lock.
            snapshot = require(id, false);
            policy.requireAllowed(actor, action, resource, snapshot.reporterId(), technician(snapshot), at);
            var recipients = action == Action.COMPLETE
                    ? policy.systemAdministrators(at).stream().distinct().toList() : List.<String>of();
            var order = require(id, true);
            if (action == Action.COMPLETE) {
                at = clock.instant();
                order = escalateLocked(order, at, recipients);
            }
            var next = transition.apply(order, at);
            if (next != order) store.update(next);
            String event = action == Action.INSPECT ? next.state().name() : action.name();
            append(next, event, actor, detail, at);
            return view(next);
        });
    }

    private void append(RepairOrder order, String action, String actor, String detail, Instant at) {
        store.append(order.id(), new Event(action, actor, detail, at));
        audit.record(order.id(), action, actor, at);
    }

    private RepairOrder require(UUID id, boolean lock) {
        return store.find(id, lock).orElseThrow(() -> new NoSuchElementException("工单不存在"));
    }

    private View view(RepairOrder order) {
        return new View(order.id(), resource(order), order.state().name(), order.reporterId(), order.description(),
                technician(order), order.reportedAt(), order.startedAt(), order.round(), order.escalated(),
                store.history(order.id()));
    }

    private static RepairEffect effect(RepairOrder order, String actor, Instant at, String reason) {
        return new RepairEffect(order.id(), resource(order), actor, at, reason);
    }

    private static String technician(RepairOrder order) {
        return order.assignment() == null ? null : order.assignment().technicianId();
    }

    private static Resource resource(RepairOrder order) {
        return order.resource().seatId() == null ? new RoomRef(order.resource().roomId())
                : new SeatRef(order.resource().roomId(), order.resource().seatId());
    }

    private static RepairOrder.Resource domain(Resource resource) {
        return new RepairOrder.Resource(resource.roomId(), resource instanceof SeatRef seat ? seat.seatId() : null);
    }
}
