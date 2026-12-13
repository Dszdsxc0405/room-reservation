package org.roomreservation.platform.internal.messaging;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("web-demo")
class WebDemoNoticeJob {
    private final JdbcInAppNoticeDispatcher dispatcher;

    WebDemoNoticeJob(JdbcInAppNoticeDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelay = 1000)
    void deliverNotices() {
        for (int count = 0; count < 30 && dispatcher.deliverNext(); count++) {
            // Each delivery owns its own transaction.
        }
    }
}
