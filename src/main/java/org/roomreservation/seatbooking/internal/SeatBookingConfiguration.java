package org.roomreservation.seatbooking.internal;

import java.time.Clock;
import org.roomreservation.platform.DailyRoomCodeFacts;
import org.roomreservation.platform.DailyRoomCodeUnavailableException;
import org.roomreservation.platform.InAppNoticePort;
import org.roomreservation.platform.NoticeEvent;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.seatbooking.SeatBookings;
import org.roomreservation.seatbooking.SeatRestrictionPort;
import org.roomreservation.seatbooking.internal.application.CheckInService;
import org.roomreservation.seatbooking.internal.persistence.BookingCoordinationLocks;
import org.roomreservation.seatbooking.internal.persistence.JdbcBookingLifecycleStore;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatBookings;
import org.roomreservation.seatbooking.internal.persistence.JdbcSeatRestrictions;
import org.roomreservation.seatbooking.internal.persistence.NoShowNoticeWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires M1 onto D's public ports when the integrated application runs. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class SeatBookingConfiguration {
    @Bean
    NoShowNoticeWriter m1NoShowNotices(InAppNoticePort notices) {
        return (bookingId, studentId, at) -> notices.enqueue(new NoticeEvent(bookingId, "NO_SHOW",
                "BOOKING_NO_SHOW", "SEAT_BOOKING", bookingId, studentId,
                "你的座位预约超过签到截止仍未签到，已取消并记一次违约。", at));
    }

    @Bean
    SeatRestrictionPort m1SeatRestrictions(JdbcTemplate jdbc, BookingCoordinationLocks locks,
                                           InAppNoticePort notices, NoShowNoticeWriter noShow) {
        return new JdbcSeatRestrictions(jdbc, locks, notices, noShow, Clock.systemUTC());
    }

    @Bean
    JdbcSeatBookings m1SeatBookings(JdbcTemplate jdbc, PlatformTransactionManager tx,
                                    BookingCoordinationLocks locks, PlatformFacts platform) {
        return new JdbcSeatBookings(jdbc, tx, locks, new PlatformSeatFacts(platform), Clock.systemUTC());
    }

    @Bean
    CheckInService m1CheckIns(JdbcTemplate jdbc, PlatformTransactionManager tx, BookingCoordinationLocks locks,
                              DailyRoomCodeFacts codes, NoShowNoticeWriter noShow) {
        var store = new JdbcBookingLifecycleStore(jdbc, tx, locks,
                (roomId, start) -> {
                    var fact = codes.lockForBookingUseDate(roomId, start);
                    return fact::matches;
                }, noShow);
        CheckInService.CodeCheck check = (roomId, start, code, at) -> {
            try {
                return codes.lockForBookingUseDate(roomId, start).matches(code);
            } catch (DailyRoomCodeUnavailableException missing) {
                return false;
            }
        };
        return new CheckInService(store, check, Clock.systemUTC());
    }

    @Bean
    SeatBookings m1Bookings(JdbcSeatBookings bookings, CheckInService checkIns, JdbcTemplate jdbc) {
        return new SeatBookingFacade(bookings, checkIns, jdbc);
    }

    @Bean
    NoShowJob m1NoShowJob(CheckInService checkIns) {
        return new NoShowJob(checkIns);
    }

    record NoShowJob(CheckInService checkIns) {
        private static final Logger LOG = LoggerFactory.getLogger(NoShowJob.class);

        @Scheduled(fixedDelayString = "${room-reservation.m1.no-show-delay-ms:30000}")
        void run() {
            try {
                checkIns.handleDueNoShows(100);
            } catch (RuntimeException failure) {
                LOG.warn("M1 no-show batch failed; the next run retries", failure);
            }
        }
    }
}
