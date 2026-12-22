package com.staydesk.exception;

/**
 * The action is allowed, but only with a manager's approval, and none was given. Distinct from
 * {@link ManagerApprovalDeniedException}, which means an approval was tried and refused, so the
 * screen knows to ask for a manager rather than report a failure.
 */
public class ApprovalRequiredException extends RuntimeException {
    public ApprovalRequiredException(String reason) {
        super(reason);
    }
}
