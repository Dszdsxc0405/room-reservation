package org.roomreservation.maintenance.internal;

import java.time.Clock;
import org.roomreservation.maintenance.MaintenanceDependencies.Applications;
import org.roomreservation.maintenance.MaintenanceDependencies.Audit;
import org.roomreservation.maintenance.MaintenanceDependencies.Policy;
import org.roomreservation.maintenance.MaintenanceDependencies.Seats;
import org.roomreservation.platform.InAppNoticePort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 由联调模块提供全部适配器后启用 M3。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "room-reservation.m3.enabled", havingValue = "true")
@EnableScheduling
class MaintenanceConfiguration {
    @Bean
    RepairService repairService(JdbcTemplate jdbc, PlatformTransactionManager tx, Policy policy, Seats seats,
                                Applications applications, Audit audit, InAppNoticePort notices, ObjectProvider<Clock> clocks) {
        return new RepairService(new RepairStore(jdbc), new TransactionTemplate(tx), policy, seats, applications,
                audit, notices, clocks.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    EscalationJob repairEscalationJob(RepairService repairs) { return new EscalationJob(repairs); }

    record EscalationJob(RepairService repairs) {
        @Scheduled(fixedDelayString = "${room-reservation.m3.scan-delay:60000}")
        void scan() { repairs.escalateDueOrders(); }
    }
}
