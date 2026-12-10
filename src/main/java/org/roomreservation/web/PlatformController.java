package org.roomreservation.web;

import java.util.List;
import java.util.NoSuchElementException;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.UserAccounts;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** D reads: current user, rooms and seats, and the in-app inbox. */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "room-reservation.integration.enabled", havingValue = "true")
class PlatformController {
    record RoomView(PlatformFacts.Room room, List<PlatformFacts.Seat> seats) {}

    private final PlatformFacts platform;
    private final UserAccounts accounts;

    PlatformController(PlatformFacts platform, UserAccounts accounts) {
        this.platform = platform;
        this.accounts = accounts;
    }

    @GetMapping("/me")
    PlatformFacts.Actor me(@RequestAttribute(BasicAuthFilter.USER) String user) {
        return platform.actor(user).orElseThrow(NoSuchElementException::new);
    }

    @GetMapping("/rooms")
    List<RoomView> rooms() {
        return platform.rooms().stream().map(room -> new RoomView(room, platform.seats(room.roomId()))).toList();
    }

    @GetMapping("/rooms/{roomId}")
    RoomView room(@PathVariable String roomId) {
        var room = platform.room(roomId).orElseThrow(NoSuchElementException::new);
        return new RoomView(room, platform.seats(roomId));
    }

    @GetMapping("/notices")
    List<UserAccounts.InboxMessage> notices(@RequestAttribute(BasicAuthFilter.USER) String user,
                                            @RequestParam(defaultValue = "50") int limit) {
        return accounts.inbox(user, limit);
    }
}
