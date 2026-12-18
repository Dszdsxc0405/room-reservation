package org.roomreservation.workflow;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.roomreservation.platform.PlatformFacts;
import org.roomreservation.platform.PlatformFacts.Seat;
import org.roomreservation.platform.RoomOperations;
import org.roomreservation.seatbooking.BookingReports;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Lazy
public class OperationsWorkflow {
    private static final int PAGE_SIZE = 50;
    private final PlatformFacts facts;
    private final RoomOperations operations;
    private final BookingReports bookings;

    public OperationsWorkflow(PlatformFacts facts, RoomOperations operations, BookingReports bookings) {
        this.facts = facts;
        this.operations = operations;
        this.bookings = bookings;
    }

    public record Detail(BookingReports.Fact booking, String studentName, String seatCode) {}
    public record Report(int total, int cancelled, int checkedIn, int violations, Double checkInRate,
                         List<Detail> rows) {}

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Report report(String actor, String room, LocalDate date, int page) {
        if (page < 0 || date == null) throw new IllegalArgumentException("日期或页码无效");
        operations.authorize(actor, room);
        var codes = facts.seats(room).stream().collect(Collectors.toMap(Seat::seatId, Seat::code));
        var rows = new ArrayList<Detail>();
        int total = 0, cancelled = 0, checked = 0, violations = 0, eligible = 0;
        // Totals cover the entire use day, even when only one page of names is returned.
        for (int index = 0; ; index++) {
            var batch = bookings.page(actor, room, date, index, PAGE_SIZE);
            for (var b : batch) {
                total++;
                if (b.cancelReason() != null) cancelled++;
                if (b.violationAt() != null) violations++;
                if (b.checkedInAt() != null && b.cancelReason() == null) checked++;
                if (b.violationAt() != null || (b.checkedInAt() != null && b.cancelReason() == null)) eligible++;
                if (index == page) {
                    String name = facts.actor(b.studentId()).map(PlatformFacts.Actor::displayName).orElse(b.studentId());
                    rows.add(new Detail(b, name, codes.getOrDefault(b.seatId(), b.seatId())));
                }
            }
            if (batch.size() < PAGE_SIZE) break;
        }
        return new Report(total, cancelled, checked, violations, eligible == 0 ? null : (double) checked / eligible, rows);
    }
}
