package org.roomreservation.platform;

import java.time.Instant;

/** Joins the caller's transaction; a repeated identical record is stored once. */
public interface AuditPort {
    void record(String module, String subjectType, String subjectId, String action, String actorId, Instant at);
}
