package org.roomreservation.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.roomreservation.seatbooking.SeatBookings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M1 seat search, booking and check-in (BP-01/BP-02). */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class SeatBookingController {
    record BookRequest(String roomId, String seatId, Instant start, Instant end) {}

    record CheckInRequest(String code) {}

    private final SeatBookings bookings;

    SeatBookingController(SeatBookings bookings) {
        this.bookings = bookings;
    }

    @GetMapping("/seats")
    List<SeatBookings.SeatOption> search(@RequestAttribute(BasicAuthFilter.USER) String user,
                                         @RequestParam Instant start, @RequestParam Instant end,
                                         @RequestParam(defaultValue = "false") boolean outlet) {
        return bookings.search(user, start, end, outlet);
    }

    @PostMapping("/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, String> book(@RequestAttribute(BasicAuthFilter.USER) String user, @RequestBody BookRequest body) {
        return Map.of("bookingId", bookings.book(user, body.roomId(), body.seatId(), body.start(), body.end()));
    }

    @GetMapping("/bookings")
    List<SeatBookings.BookingView> mine(@RequestAttribute(BasicAuthFilter.USER) String user) {
        return bookings.mine(user);
    }

    @PostMapping("/bookings/{bookingId}/check-in")
    Map<String, String> checkIn(@RequestAttribute(BasicAuthFilter.USER) String user, @PathVariable String bookingId,
                                @RequestBody CheckInRequest body) {
        return Map.of("result", bookings.checkIn(bookingId, user, body.code() == null ? "" : body.code()));
    }
}
