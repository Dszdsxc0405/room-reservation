package org.roomreservation.platform;

import java.time.Instant;
import java.util.List;

public interface InboxPort {
    record Message(long id, String text, Instant sentAt) {}
    List<Message> forRecipient(String actor);
}
