package org.roomreservation.roomapplication.internal;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.roomapplication.RoomApplications.State;
import org.roomreservation.roomapplication.RoomApplications.Slot;
import org.roomreservation.roomapplication.RoomApplicationDependencies.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.roomreservation.seatbooking.RoomBookingLock;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "room-reservation.m2.enabled", havingValue = "true")
class RoomApplicationConfiguration {
    @Bean
    ApplicationStore m2ApplicationStore(JdbcTemplate jdbc) {
        return new ApplicationStore(jdbc);
    }

    @Bean
    RoomApplicationService m2RoomApplicationService(ApplicationStore store, Policy policy, Repairs repairs,
            Seats seats, InAppNoticePort notices, ObjectProvider<Clock> clocks,
            @Value("${room-reservation.m2.school-zone:Asia/Shanghai}") String zone) {
        return new RoomApplicationService(store, policy, repairs, seats, notices,
                clocks.getIfAvailable(() -> Clock.system(ZoneId.of(zone))));
    }

    @Bean
    ExpirationJob m2ExpirationJob(ApplicationStore store, RoomApplicationService service, ObjectProvider<Clock> clocks,
            @Value("${room-reservation.m2.school-zone:Asia/Shanghai}") String zone) {
        return new ExpirationJob(store, service, clocks.getIfAvailable(() -> Clock.system(ZoneId.of(zone))));
    }

    static class ExpirationJob {
        private static final Logger LOG = LoggerFactory.getLogger(ExpirationJob.class);

        private final ApplicationStore store;
        private final RoomApplicationService service;
        private final Clock clock;

        ExpirationJob(ApplicationStore store, RoomApplicationService service, Clock clock) {
            this.store = store;
            this.service = service;
            this.clock = clock;
        }

        @Scheduled(fixedDelayString = "${room-reservation.m2.expiry-delay-ms:30000}")
        public void expireDue() {
            for (var id : store.due(clock.instant())) {
                try {
                    service.expire(id);
                } catch (RuntimeException failure) {
                    LOG.error("Could not expire room application {}", id, failure);
                }
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("m2-demo")
    @ConditionalOnProperty(name = "room-reservation.m2.enabled", havingValue = "true")
    static class DemoAdapters {
        private static final Logger LOG = LoggerFactory.getLogger(DemoAdapters.class);
        private static final Set<String> ROOMS = Set.of("demo-campus", "demo-dept", "demo-repair", "demo-seat-repair");

        @Bean
        Policy m2DemoPolicy(@Value("${room-reservation.m2.school-zone:Asia/Shanghai}") String zone) {
            var schoolZone = ZoneId.of(zone);
            return new Policy() {
                @Override
                public Eligibility eligibility(String applicant, Slot slot) {
                    ApplicantKind kind = switch (applicant) {
                        case "demo-staff" -> ApplicantKind.STAFF;
                        case "demo-student", "demo-other-student" -> ApplicantKind.STUDENT;
                        default -> ApplicantKind.OTHER;
                    };
                    String department = applicant.equals("demo-other-student") ? "other" : "demo";
                    String roomDepartment = slot.roomId().equals("demo-dept") ? "demo" : null;
                    boolean open = slot.start().atZone(schoolZone).getHour() >= 8
                            && !slot.end().atZone(schoolZone).toLocalTime().isAfter(LocalTime.of(22, 0));
                    return new Eligibility(kind, department, ROOMS.contains(slot.roomId()),
                            roomDepartment, open, 8, List.of());
                }

                @Override
                public boolean canReview(String reviewer, String roomId, State stage) {
                    return ROOMS.contains(roomId) && switch (stage) {
                        case ROOM_REVIEW -> reviewer.equals("demo-room-admin");
                        case SYSTEM_REVIEW -> reviewer.equals("demo-system-admin");
                        default -> false;
                    };
                }
            };
        }

        @Bean
        Repairs m2DemoRepairs() {
            return slot -> new RepairStatus(slot.roomId().equals("demo-repair"),
                    slot.roomId().equals("demo-seat-repair") ? List.of("demo-seat-01") : List.of());
        }

        @Bean
        Seats m2DemoSeats(RoomBookingLock locks) {
            return new Seats() {
                @Override
                public void lockRoom(String roomId) {
                    locks.roomExclusive(roomId);
                }

                @Override
                public void restrict(SeatChange change) {
                    LOG.info("Demo M1: simulate occupancy check, restriction and cancellation for {}", change);
                }

                @Override
                public void release(SeatChange change) {
                    LOG.info("Demo M1: simulate releasing source {}", change);
                }
            };
        }
    }
}
