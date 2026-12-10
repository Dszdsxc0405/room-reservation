package org.roomreservation.platform;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** D-owned sign-in and in-app inbox reads for the HTTP entry point. */
public interface UserAccounts {
    record InboxMessage(long noticeId, String content, Instant visibleAt) {}

    /** Returns the user ID when the active account exists and the password matches. */
    Optional<String> authenticate(String userId, String password);

    List<InboxMessage> inbox(String userId, int limit);
}
