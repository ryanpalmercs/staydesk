package com.staydesk.exception;

/** A manager approval was refused. Deliberately says nothing about which part was wrong. */
public class ManagerApprovalDeniedException extends RuntimeException {
    public ManagerApprovalDeniedException() {
        super("Manager approval denied.");
    }
}
