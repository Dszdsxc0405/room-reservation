package org.roomreservation.maintenance;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.roomreservation.maintenance.MaintenancePort.Action;
import org.roomreservation.maintenance.MaintenancePort.Resource;

/** M3 对其他模块公开能力的需求，由联调适配器提供。 */
public final class MaintenanceDependencies {
    private MaintenanceDependencies() {}

    public interface Policy {
        /** 校验资源归属及当前授权。写入场景中锁定 D 的当前事实直至提交。 */
        void requireAllowed(String actor, Action action, Resource resource, String reporter,
                            String technician, Instant at);
        void requireTechnician(String actor, String roomId, Instant at);
        List<String> systemAdministrators(Instant at);
    }

    public record RepairEffect(UUID workOrderId, Resource resource, String actor, Instant at, String reason) {}

    public interface Seats {
        /** 教室操作取独占锁；座位操作先取教室共享锁，再取座位独占锁。 */
        void lock(Resource resource);
        /** M1 在同一事务施加 M3_REPAIR 来源，按 AC-21 处理个人预约、违约和通知。 */
        void restrict(RepairEffect effect);
        void release(RepairEffect effect);
        Optional<Instant> protectedUseEnd(Resource resource, Instant at);
    }

    public interface Applications {
        /** 仅教室工单调用。M2 在同一事务取消未来安排并处理本模块来源。 */
        void cancelFuture(RepairEffect effect);
        Optional<Instant> protectedUseEnd(String roomId, Instant at);
    }

    public interface Audit {
        void record(UUID workOrderId, String action, String actor, Instant at);
    }
}
