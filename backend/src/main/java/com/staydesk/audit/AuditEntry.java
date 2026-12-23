package com.staydesk.audit;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;

/** A recorded audit event, as the History view shows it. {@code approverName} is the manager who approved it, if one did. */
public record AuditEntry(long id, OffsetDateTime occurredAt, String actorName, AuditAction action, String entityType, String entityId,
                         Integer reservationId, Integer folioId, BigDecimal amount, Integer managerApprovalId,
                         String approverName, Map<String, Object> details) {
}
