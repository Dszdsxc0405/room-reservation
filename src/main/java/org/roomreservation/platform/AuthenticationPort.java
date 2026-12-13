package org.roomreservation.platform;

import java.util.Optional;

/** Supplies the authenticated identity to the web session. */
public interface AuthenticationPort {
    Optional<ResourceFactsPort.Actor> authenticate(String username, String password);
}
