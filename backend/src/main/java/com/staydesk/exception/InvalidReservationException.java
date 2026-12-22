package com.staydesk.exception;

public class InvalidReservationException extends RuntimeException {
    public InvalidReservationException() {
        super("Invalid reservation");
    }

    /** A specific reason, shown to staff as-is. */
    public InvalidReservationException(String message) {
        super(message);
    }
}
