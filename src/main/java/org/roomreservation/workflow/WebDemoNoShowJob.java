package org.roomreservation.workflow;

import org.roomreservation.seatbooking.SeatBookingPort;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("web-demo")
class WebDemoNoShowJob {
    private final SeatBookingPort bookings;

    WebDemoNoShowJob(SeatBookingPort bookings) {
        this.bookings = bookings;
    }

    @Scheduled(fixedDelay = 2000)
    void resolve() {
        bookings.processNoShows(100);
    }
}
