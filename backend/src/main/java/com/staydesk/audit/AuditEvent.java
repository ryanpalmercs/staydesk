package com.staydesk.audit;

import com.staydesk.model.Reservation;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One action to record. Build it with a factory for what it's about and add what applies:
 * <pre>
 *     audit.record(AuditEvent.reservation(AuditAction.CANCELLED, reservation).withAmount(refunded));
 * </pre>
 * {@code details} holds IDs and changed field names, never guest PII. The actor is filled in by
 * {@link AuditService}, not by callers.
 */
public record AuditEvent(AuditAction action, String entityType, String entityId, Integer reservationId, Integer folioId,
                         BigDecimal amount, Integer managerApprovalId, Map<String, Object> details) {

    public AuditEvent {
        details = details == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public static AuditEvent reservation(AuditAction action, Reservation reservation) {
        return new AuditEvent(action, "RESERVATION", String.valueOf(reservation.id()), reservation.id(), reservation.folioId(),
                null, null, null);
    }

    public static AuditEvent folio(AuditAction action, int folioId) {
        return new AuditEvent(action, "FOLIO", String.valueOf(folioId), null, folioId, null, null, null);
    }

    public static AuditEvent of(AuditAction action, String entityType, String entityId) {
        return new AuditEvent(action, entityType, entityId, null, null, null, null, null);
    }

    public AuditEvent withAmount(BigDecimal amount) {
        return new AuditEvent(action, entityType, entityId, reservationId, folioId, amount, managerApprovalId, details);
    }

    public AuditEvent withApproval(Integer managerApprovalId) {
        return new AuditEvent(action, entityType, entityId, reservationId, folioId, amount, managerApprovalId, details);
    }

    public AuditEvent withDetail(String key, Object value) {
        Map<String, Object> more = new LinkedHashMap<>(details);
        more.put(key, value);
        return new AuditEvent(action, entityType, entityId, reservationId, folioId, amount, managerApprovalId, more);
    }
}
