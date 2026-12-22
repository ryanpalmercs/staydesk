package com.staydesk.exception;

public class NoRoomAvailableException extends RuntimeException {
    public NoRoomAvailableException() {
        super("No physical room of this type is currently free to check in to");
    }

    /** A specific reason, shown to staff as-is. */
    public NoRoomAvailableException(String message) {
        super(message);
    }
}
