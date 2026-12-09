package org.roomreservation.seatbooking;

/** Coordinates whole-room operations with seat bookings in the caller's transaction. */
public interface RoomBookingLock {
    void roomExclusive(String roomId);
}
