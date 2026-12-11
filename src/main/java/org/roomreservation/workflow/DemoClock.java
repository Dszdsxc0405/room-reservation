package org.roomreservation.workflow;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("web-demo")
public final class DemoClock extends Clock {
    private static final ZoneId SCHOOL_ZONE = ZoneId.of("Asia/Shanghai");
    private final AtomicReference<Instant> time = new AtomicReference<>(
            LocalDate.now(SCHOOL_ZONE).atTime(9, 50).atZone(SCHOOL_ZONE).toInstant());

    @Override public ZoneId getZone() { return SCHOOL_ZONE; }

    @Override public Clock withZone(ZoneId zone) {
        return new Clock() {
            @Override public ZoneId getZone() { return zone; }
            @Override public Clock withZone(ZoneId next) { return DemoClock.this.withZone(next); }
            @Override public Instant instant() { return DemoClock.this.instant(); }
        };
    }

    @Override public Instant instant() { return time.get(); }

    public Instant advance(int minutes) {
        if (minutes < 1 || minutes > 1440) throw new IllegalArgumentException("每次可推进 1 至 1440 分钟");
        return time.updateAndGet(at -> at.plusSeconds(minutes * 60L));
    }
}
