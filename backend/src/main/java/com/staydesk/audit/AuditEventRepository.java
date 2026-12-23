package com.staydesk.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Writes and reads audit_events. Rows are only ever inserted. */
@Repository
public class AuditEventRepository {

    private static final TypeReference<Map<String, Object>> DETAILS = new TypeReference<>() { };

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuditEventRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void insert(AuditEvent event, UUID actorAccountId, String actorName) {
        jdbcTemplate.update("""
                INSERT INTO audit_events (actor_account_id, actor_name, action, entity_type, entity_id, reservation_id, folio_id,
                                          amount, manager_approval_id, details)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSONB))
                """, actorAccountId, actorName, event.action().name(), event.entityType(), event.entityId(), event.reservationId(),
                event.folioId(), event.amount(), event.managerApprovalId(), toJson(event.details()));
    }

    /**
     * A reservation's history, oldest first: its own events, plus folio-level events (an extra
     * added, a folio charge) on its folio that aren't tied to another reservation.
     */
    public List<AuditEntry> findForReservation(int reservationId, Integer folioId) {
        return jdbcTemplate.query("""
                SELECT ae.*, approver.username AS approver_name
                FROM audit_events ae
                LEFT JOIN manager_approvals ma ON ma.id = ae.manager_approval_id
                LEFT JOIN employees approver ON approver.id = ma.approver_employee_id
                WHERE ae.reservation_id = ?
                   OR (ae.reservation_id IS NULL AND ae.folio_id = ?)
                ORDER BY ae.occurred_at, ae.id
                """, this::toEntry, reservationId, folioId);
    }

    private AuditEntry toEntry(ResultSet rs, int rowNum) throws SQLException {
        return new AuditEntry(rs.getLong("id"), rs.getObject("occurred_at", OffsetDateTime.class), rs.getString("actor_name"),
                AuditAction.valueOf(rs.getString("action")), rs.getString("entity_type"), rs.getString("entity_id"),
                (Integer) rs.getObject("reservation_id"), (Integer) rs.getObject("folio_id"), rs.getBigDecimal("amount"),
                (Integer) rs.getObject("manager_approval_id"), rs.getString("approver_name"), fromJson(rs.getString("details")));
    }

    private String toJson(Map<String, Object> details) {
        if (details.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Audit details couldn't be written as JSON", e);
        }
    }

    private Map<String, Object> fromJson(String json) {
        if (json == null) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, DETAILS);
        } catch (JsonProcessingException e) {
            return Map.of("unreadable", json);
        }
    }
}
