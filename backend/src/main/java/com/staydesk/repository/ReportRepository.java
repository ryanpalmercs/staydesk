package com.staydesk.repository;

import com.staydesk.model.TerminalTransaction;
import com.staydesk.model.reporting.GuestCountRow;
import com.staydesk.model.reporting.RoomReportRow;
import com.staydesk.model.reporting.TerminalTransactionReportRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The report's figures. Every date range is inclusive of both ends, as the Reports page sends it.
 * <p>
 * <b>Revenue</b> is what guests owe for their stays: the folio's CHARGE lines (room nights, extras,
 * and the nights kept under the refund policy) plus approved incident charges that were collected.
 * Each dollar belongs to one reservation, and falls in the period that reservation checks in. A
 * line carries its reservation (since 3.0.0); an older line, or a folio-level one, belongs to the
 * folio's first reservation, so a multi-room booking's shared folio is counted once, not once per
 * room. A cancelled stay counts only its forfeited first night: before 3.0.0, cancelling left the
 * whole stay's lines on the folio, and those were never collected.
 * <p>
 * Payments aren't revenue here: a terminal or card-on-file charge for an extension or an extra is
 * recorded as an INCIDENT_CHARGE payment, but what it paid for is already a CHARGE line. Only
 * payments made for an incident charge request are added.
 * <p>
 * <b>Booked nights</b> are each non-cancelled stay's nights that fall inside the range.
 */
@Repository
public class ReportRepository {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReportRepository.class);

    // Who each folio belongs to when a line doesn't say: its first reservation.
    private static final String FOLIO_OWNER = """
            folio_owner AS (
                SELECT folio_id, MIN(id) AS reservation_id
                FROM reservations
                GROUP BY folio_id
            )
            """;

    // Revenue lines for stays checking in within the range, each tied to its reservation.
    private static final String REVENUE_LINES = "WITH " + FOLIO_OWNER + """
            ,
            revenue_lines AS (
                SELECT COALESCE(fi.reservation_id, fo.reservation_id) AS reservation_id, fi.amount, fi.description, FALSE AS incident
                FROM folio_items fi
                JOIN folio_owner fo ON fo.folio_id = fi.folio_id
                WHERE fi.type = 'CHARGE'
                UNION ALL
                SELECT fo.reservation_id, fp.captured_amount, icr.reason, TRUE
                FROM incident_charge_requests icr
                JOIN folio_payments fp ON fp.id = icr.folio_payment_id
                JOIN folio_owner fo ON fo.folio_id = icr.folio_id
                WHERE fp.status IN ('CAPTURED', 'PARTIALLY_REFUNDED')
            ),
            counted AS (
                SELECT r.id AS reservation_id, r.room_id, r.guest_count, rl.amount
                FROM revenue_lines rl
                JOIN reservations r ON r.id = rl.reservation_id
                WHERE r.check_in_date >= :start AND r.check_in_date < :endExclusive
                  AND (r.status <> 'CANCELLED' OR rl.incident OR rl.description = 'FORFEITED FIRST NIGHT')
            )
            """;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public ReportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    private static MapSqlParameterSource range(LocalDate startDate, LocalDate endDate) {
        return new MapSqlParameterSource()
                .addValue("start", startDate)
                .addValue("endExclusive", endDate.plusDays(1));
    }

    public BigDecimal getTotalRevenue(LocalDate startDate, LocalDate endDate) {
        String sql = REVENUE_LINES + "SELECT COALESCE(SUM(amount), 0) FROM counted";

        LOGGER.debug("SQL: {}", sql);

        return namedJdbcTemplate.queryForObject(sql, range(startDate, endDate), BigDecimal.class);
    }

    /** TAX lines for stays checking in within the range, attributed the same way as revenue. */
    public BigDecimal getTotalTax(LocalDate startDate, LocalDate endDate) {
        String sql = "WITH " + FOLIO_OWNER + """
                SELECT COALESCE(SUM(fi.amount), 0)
                FROM folio_items fi
                JOIN folio_owner fo ON fo.folio_id = fi.folio_id
                JOIN reservations r ON r.id = COALESCE(fi.reservation_id, fo.reservation_id)
                WHERE fi.type = 'TAX'
                  AND r.status <> 'CANCELLED'
                  AND r.check_in_date >= :start AND r.check_in_date < :endExclusive
                """;

        LOGGER.debug("SQL: {}", sql);

        return namedJdbcTemplate.queryForObject(sql, range(startDate, endDate), BigDecimal.class);
    }

    public Integer getTotalRoomCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rooms", Integer.class);
    }

    /**
     * Stays checking in within the range, by guest count: how many (cancelled ones aren't counted)
     * and their revenue (which includes a cancelled stay's forfeited night).
     */
    public List<GuestCountRow> getGuestCountBreakdown(LocalDate startDate, LocalDate endDate) {
        String sql = REVENUE_LINES + """
                SELECT r.guest_count,
                       COUNT(*) FILTER (WHERE r.status <> 'CANCELLED') AS reservation_count,
                       COALESCE(SUM(rev.revenue), 0) AS revenue
                FROM reservations r
                LEFT JOIN (SELECT reservation_id, SUM(amount) AS revenue FROM counted GROUP BY reservation_id) rev
                       ON rev.reservation_id = r.id
                WHERE r.check_in_date >= :start AND r.check_in_date < :endExclusive
                GROUP BY r.guest_count
                HAVING COUNT(*) FILTER (WHERE r.status <> 'CANCELLED') > 0 OR COALESCE(SUM(rev.revenue), 0) <> 0
                ORDER BY r.guest_count
                """;

        LOGGER.debug("SQL: {}", sql);

        return namedJdbcTemplate.query(sql, range(startDate, endDate),
                (rs, rowNum) -> new GuestCountRow(
                        rs.getInt("guest_count"),
                        rs.getInt("reservation_count"),
                        rs.getBigDecimal("revenue")
                ));
    }

    /**
     * Every room's booked nights inside the range, and the revenue of the stays in that room that
     * check in within it. Nights and revenue are summed separately, so one doesn't multiply the other.
     */
    public List<RoomReportRow> getByRoom(LocalDate startDate, LocalDate endDate) {
        String sql = REVENUE_LINES + """
                SELECT ro.id AS room_id,
                       ro.room_number,
                       COALESCE(nights.booked_nights, 0) AS booked_nights,
                       COALESCE(rev.revenue, 0) AS revenue
                FROM rooms ro
                LEFT JOIN (
                    SELECT r.room_id, SUM(LEAST(r.check_out_date, :endExclusive) - GREATEST(r.check_in_date, :start)) AS booked_nights
                    FROM reservations r
                    WHERE r.room_id IS NOT NULL
                      AND r.status <> 'CANCELLED'
                      AND r.check_in_date < :endExclusive AND r.check_out_date > :start
                    GROUP BY r.room_id
                ) nights ON nights.room_id = ro.id
                LEFT JOIN (
                    SELECT room_id, SUM(amount) AS revenue
                    FROM counted
                    WHERE room_id IS NOT NULL
                    GROUP BY room_id
                ) rev ON rev.room_id = ro.id
                ORDER BY booked_nights DESC, ro.room_number
                """;

        LOGGER.debug("SQL: {}", sql);

        return namedJdbcTemplate.query(sql, range(startDate, endDate),
                (rs, rowNum) -> new RoomReportRow(
                        rs.getInt("room_id"),
                        rs.getInt("room_number"),
                        rs.getInt("booked_nights"),
                        0,
                        BigDecimal.ZERO,
                        rs.getBigDecimal("revenue")
                ));
    }

    /**
     * Placeholder terminal-transactions metrics (issue #206): counts and dollar volume per
     * operation/status for transactions made within the range. Total count and completed-volume
     * stats are derived from this in {@code ReportService} rather than queried separately.
     */
    public List<TerminalTransactionReportRow> getTerminalTransactionBreakdown(LocalDate startDate, LocalDate endDate) {
        String sql = """
                SELECT tt.operation, tt.status, COUNT(*) AS transaction_count, COALESCE(SUM(tt.amount), 0) AS total_amount
                FROM terminal_transactions tt
                WHERE tt.created_at::date >= :start AND tt.created_at::date < :endExclusive
                GROUP BY tt.operation, tt.status
                ORDER BY tt.operation, tt.status
                """;

        LOGGER.debug("SQL: {}", sql);

        return namedJdbcTemplate.query(sql, range(startDate, endDate),
                (rs, rowNum) -> new TerminalTransactionReportRow(
                        TerminalTransaction.Operation.valueOf(rs.getString("operation")),
                        TerminalTransaction.Status.valueOf(rs.getString("status")),
                        rs.getInt("transaction_count"),
                        rs.getBigDecimal("total_amount")
                ));
    }
}
