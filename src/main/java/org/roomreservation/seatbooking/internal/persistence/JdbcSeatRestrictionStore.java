package org.roomreservation.seatbooking.internal.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/** M1 persistence for restrictions with a continuous time range. Call inside the business transaction. */
final class JdbcSeatRestrictionStore {
    enum SourceType { M2_APPROVAL, M3_REPAIR, D_SEAT_RETIREMENT }
    enum InsertResult { INSERTED, REPLAY, SOURCE_CONFLICT }

    record Source(SourceType type, String id) {
        Source {
            Objects.requireNonNull(type);
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Source ID must be present");
            }
        }
    }

    record Target(String roomId, String seatId) {
        Target {
            if (roomId == null || roomId.isBlank() || (seatId != null && seatId.isBlank())) {
                throw new IllegalArgumentException("Invalid restriction target");
            }
        }
    }

    private final JdbcTemplate jdbc;
    private final BookingCoordinationLocks locks;

    JdbcSeatRestrictionStore(JdbcTemplate jdbc, BookingCoordinationLocks locks) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.locks = Objects.requireNonNull(locks);
    }

    // A null requested start means immediate; the actual decision time can change on retry.
    InsertResult insert(Source source, Target target, Instant requestedStart, Instant end, Instant at) {
        boolean immediate = requestedStart == null;
        lockTarget(target);
        OffsetDateTime startValue = utc(immediate ? at : requestedStart);
        OffsetDateTime endValue = end == null ? null : utc(end);
        int inserted = jdbc.update("""
                INSERT INTO m1_seat_restriction (source_type, source_id, room_id, seat_id,
                    effective_start, effective_end, applied_at, immediate)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (source_type, source_id) DO NOTHING
                """, source.type().name(), source.id(), target.roomId(), target.seatId(),
                startValue, endValue, utc(at), immediate);
        if (inserted == 1) {
            return InsertResult.INSERTED;
        }
        // The INSERT only suppresses a conflict on the source primary key, so the existing
        // source row is present. Release retains that row. Compare its scope and fixed intent
        // without updating it, including on a replay of an already released source.
        boolean sameIntent = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT room_id = ? AND seat_id IS NOT DISTINCT FROM CAST(? AS text)
                   AND immediate = ? AND (immediate OR effective_start = ?)
                   AND effective_end IS NOT DISTINCT FROM CAST(? AS timestamptz)
                FROM m1_seat_restriction
                WHERE source_type = ? AND source_id = ?
                """, Boolean.class, target.roomId(), target.seatId(), immediate, startValue,
                endValue, source.type().name(), source.id()));
        return sameIntent ? InsertResult.REPLAY : InsertResult.SOURCE_CONFLICT;
    }

    Optional<Instant> release(Source source, Target target, Instant at) {
        lockTarget(target);
        jdbc.update("""
                UPDATE m1_seat_restriction SET released_at = ?
                WHERE source_type = ? AND source_id = ? AND room_id = ?
                  AND seat_id IS NOT DISTINCT FROM CAST(? AS text) AND released_at IS NULL
                """, utc(at), source.type().name(), source.id(),
                target.roomId(), target.seatId());
        return jdbc.query("""
                SELECT released_at FROM m1_seat_restriction
                WHERE source_type = ? AND source_id = ? AND room_id = ?
                  AND seat_id IS NOT DISTINCT FROM CAST(? AS text)
                """, (row, index) -> row.getObject("released_at", OffsetDateTime.class).toInstant(),
                source.type().name(), source.id(), target.roomId(), target.seatId())
                .stream().findFirst();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private void lockTarget(Target target) {
        if (target.seatId() == null) {
            locks.roomExclusive(target.roomId());
        } else {
            locks.roomShared(target.roomId());
            locks.seatExclusive(target.roomId(), target.seatId());
        }
    }
}
