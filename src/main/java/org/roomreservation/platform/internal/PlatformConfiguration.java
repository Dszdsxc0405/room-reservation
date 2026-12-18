package org.roomreservation.platform.internal;

import java.time.ZoneId;
import org.roomreservation.platform.DailyRoomCodeFacts;
import org.roomreservation.platform.internal.messaging.JdbcInAppNoticeDispatcher;
import org.roomreservation.platform.internal.persistence.JdbcDailyRoomCodeFacts;
import org.roomreservation.platform.internal.persistence.JdbcRoomOperations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** D runtime wiring: code facts and the post-commit notice delivery worker. */
@Configuration(proxyBeanMethods = false)
@Import(JdbcRoomOperations.class)
@EnableScheduling
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class PlatformConfiguration {
    @Bean
    DailyRoomCodeFacts dDailyRoomCodeFacts(JdbcTemplate jdbc,
            @Value("${room-reservation.school-zone:Asia/Shanghai}") String zone) {
        return new JdbcDailyRoomCodeFacts(jdbc, ZoneId.of(zone));
    }

    @Bean
    NoticeDeliveryJob dNoticeDeliveryJob(JdbcInAppNoticeDispatcher dispatcher) {
        return new NoticeDeliveryJob(dispatcher);
    }

    record NoticeDeliveryJob(JdbcInAppNoticeDispatcher dispatcher) {
        private static final Logger LOG = LoggerFactory.getLogger(NoticeDeliveryJob.class);

        @Scheduled(fixedDelayString = "${room-reservation.d.notice-delay-ms:5000}")
        void deliver() {
            try {
                for (int i = 0; i < 100 && dispatcher.deliverNext(); i++) {
                    // Each call commits one notice in its own transaction.
                }
            } catch (RuntimeException failure) {
                LOG.warn("D notice delivery failed; pending notices stay queued", failure);
            }
        }
    }
}
