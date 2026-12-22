package com.staydesk.repository

import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

import java.time.LocalDate

/**
 * Runs the report queries against a real Postgres built from the Flyway migrations, so a query
 * that names a column the schema doesn't have fails here instead of in production (#506).
 * Skipped when Docker isn't running; CI always runs it.
 * <p>
 * The data is one January with a stay for each rule. Hand-worked figures (range 1/1 - 1/31):
 * <pre>
 *  stay  room  guests  status        check-in  revenue  why
 *  A     101   1       CHECKED_OUT   1/5       205      3 x 60 + a 25 extra with no reservation on the line (own folio)
 *  B     102   2       CHECKED_OUT   1/10      170      2 x 80 + a 10 folio-level line (first reservation on a shared folio)
 *  C     103   1       CHECKED_OUT   1/10      120      2 x 60 on B's folio
 *  D     none  2       CANCELLED     1/15      80       forfeited first night only; a stale pre-3.0.0 night isn't counted
 *  E     101   1       CHECKED_OUT   1/20      270      2 x 60 + a collected 150 incident charge (pending/rejected ones aren't)
 *  F     102   1       CHECKED_IN    1/31      120      checks in on the last day, which is included
 *  G     103   1       CHECKED_OUT   12/30     -        checked in before the range; 1 night (1/1) is still booked
 *  H     101   1       CONFIRMED     2/1       -        after the range
 * </pre>
 * A's 99 extension payment (an INCIDENT_CHARGE payment with no incident request) isn't revenue:
 * the night it paid for is already a line.
 */
@Requires({ DockerClientFactory.instance().isDockerAvailable() })
class ReportRepositorySpec extends Specification {

    static final LocalDate START = LocalDate.of(2027, 1, 1)
    static final LocalDate END = LocalDate.of(2027, 1, 31)

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
    @Shared JdbcTemplate jdbc
    @Shared ReportRepository reports

    def setupSpec() {
        postgres.start()
        def dataSource = new DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
        jdbc = new JdbcTemplate(dataSource)
        reports = new ReportRepository(jdbc)
        seedJanuary()
    }

    def cleanupSpec() {
        postgres.stop()
    }

    def "total revenue is every counted line and collected incident charge for stays checking in within the range"() {
        expect:
        reports.getTotalRevenue(START, END) == 965.00
    }

    def "total tax is the TAX lines for those stays"() {
        expect:
        reports.getTotalTax(START, END) == 5.00
    }

    def "the guest-count breakdown counts non-cancelled stays and adds up to total revenue"() {
        when:
        def rows = reports.getGuestCountBreakdown(START, END)

        then:
        rows*.guestCount() == [1, 2]
        rows*.reservationCount() == [4, 1]
        rows*.revenue() == [715.00, 250.00]
        rows*.revenue().sum() == reports.getTotalRevenue(START, END)
    }

    def "the room breakdown sums nights and revenue separately, clipping nights to the range"() {
        when:
        def rows = reports.getByRoom(START, END)

        then:
        rows*.roomNumber() == [101, 102, 103]
        rows*.bookedNights() == [5, 3, 3]
        rows*.revenue() == [475.00, 290.00, 120.00]

        and: "with the cancelled stay's forfeited night (no room), the rooms add up to total revenue"
        (rows*.revenue().sum() as BigDecimal) + 80.00 == reports.getTotalRevenue(START, END)
    }

    def "an empty range reports zeros, not errors"() {
        given:
        def start = LocalDate.of(2030, 6, 1)
        def end = LocalDate.of(2030, 6, 30)

        expect:
        reports.getTotalRevenue(start, end) == 0
        reports.getTotalTax(start, end) == 0
        reports.getGuestCountBreakdown(start, end).isEmpty()
        reports.getByRoom(start, end)*.bookedNights() == [0, 0, 0]
        reports.getTerminalTransactionBreakdown(start, end).isEmpty()
    }

    // ---------- data ----------

    private void seedJanuary() {
        int roomType = insert("INSERT INTO room_types (name) VALUES ('QUEEN') RETURNING id")
        int room101 = insert("INSERT INTO rooms (room_number, status, room_type_id) VALUES (101, 'AVAILABLE', ?) RETURNING id", roomType)
        int room102 = insert("INSERT INTO rooms (room_number, status, room_type_id) VALUES (102, 'AVAILABLE', ?) RETURNING id", roomType)
        int room103 = insert("INSERT INTO rooms (room_number, status, room_type_id) VALUES (103, 'AVAILABLE', ?) RETURNING id", roomType)

        int folioA = folio()
        int a = stay(folioA, room101, roomType, 1, 'CHECKED_OUT', '2027-01-05', '2027-01-08')
        3.times { line(folioA, a, 'GUEST ROOM', 60.00) }
        line(folioA, null, 'PET FEE', 25.00)
        line(folioA, null, 'PET FEE TAX', 5.00, 'TAX')
        payment(folioA, 'INCIDENT_CHARGE', 'CAPTURED', 99.00)

        int shared = folio()
        int b = stay(shared, room102, roomType, 2, 'CHECKED_OUT', '2027-01-10', '2027-01-12')
        int c = stay(shared, room103, roomType, 1, 'CHECKED_OUT', '2027-01-10', '2027-01-12')
        2.times { line(shared, b, 'GUEST ROOM', 80.00) }
        2.times { line(shared, c, 'GUEST ROOM', 60.00) }
        line(shared, null, 'ROLLAWAY', 10.00)

        int folioD = folio()
        int d = stay(folioD, null, roomType, 2, 'CANCELLED', '2027-01-15', '2027-01-17')
        line(folioD, d, 'FORFEITED FIRST NIGHT', 80.00)
        line(folioD, null, 'GUEST ROOM', 80.00)

        int folioE = folio()
        int e = stay(folioE, room101, roomType, 1, 'CHECKED_OUT', '2027-01-20', '2027-01-22')
        2.times { line(folioE, e, 'GUEST ROOM', 60.00) }
        int card = insert("""INSERT INTO reusable_payment_credentials (folio_id, reservation_id, provider, provider_token)
                              VALUES (?, ?, 'authorize_net', 'token') RETURNING id""", folioE, e)
        incident(folioE, card, 150.00, 'CAPTURED')
        incident(folioE, card, 40.00, null)

        int folioF = folio()
        int f = stay(folioF, room102, roomType, 1, 'CHECKED_IN', '2027-01-31', '2027-02-02')
        2.times { line(folioF, f, 'GUEST ROOM', 60.00) }

        int folioG = folio()
        int g = stay(folioG, room103, roomType, 1, 'CHECKED_OUT', '2026-12-30', '2027-01-02')
        3.times { line(folioG, g, 'GUEST ROOM', 60.00) }

        int folioH = folio()
        int h = stay(folioH, room101, roomType, 1, 'CONFIRMED', '2027-02-01', '2027-02-03')
        2.times { line(folioH, h, 'GUEST ROOM', 60.00) }
    }

    private int insert(String sql, Object... args) {
        jdbc.queryForObject(sql, Integer, args)
    }

    private int folio() {
        insert("INSERT INTO folios (status, total) VALUES ('OPEN', 0) RETURNING id")
    }

    private int stay(int folioId, Integer roomId, int roomTypeId, int guests, String status, String checkIn, String checkOut) {
        insert("""INSERT INTO reservations (folio_id, room_id, room_type_id, guest_count, status, check_in_date, check_out_date)
                  VALUES (?, ?, ?, ?, ?, ?::date, ?::date) RETURNING id""", folioId, roomId, roomTypeId, guests, status, checkIn, checkOut)
    }

    private void line(int folioId, Integer reservationId, String description, BigDecimal amount, String type = 'CHARGE') {
        jdbc.update("INSERT INTO folio_items (folio_id, reservation_id, description, amount, type) VALUES (?, ?, ?, ?, ?)",
                folioId, reservationId, description, amount, type)
    }

    private int payment(int folioId, String kind, String status, BigDecimal amount) {
        insert("""INSERT INTO folio_payments (folio_id, kind, provider, stripe_payment_intent_id, status, authorized_amount, captured_amount)
                  VALUES (?, ?, 'elavon_cpi_manual', ?, ?, ?, ?) RETURNING id""",
                folioId, kind, UUID.randomUUID().toString(), status, amount, amount)
    }

    /** An incident charge request; with a payment status it was approved and charged, without one it's still pending. */
    private void incident(int folioId, int credential, BigDecimal amount, String paymentStatus) {
        def staff = UUID.randomUUID()
        jdbc.update("INSERT INTO accounts (id, kind) VALUES (?, 'EMPLOYEE')", staff)
        Integer paymentId = paymentStatus ? payment(folioId, 'INCIDENT_CHARGE', paymentStatus, amount) : null
        jdbc.update("""INSERT INTO incident_charge_requests (folio_id, reusable_payment_credential_id, amount, reason, requested_by, status, folio_payment_id)
                       VALUES (?, ?, ?, 'Smoking in room', ?, ?, ?)""",
                folioId, credential, amount, staff, paymentStatus ? 'APPROVED' : 'PENDING', paymentId)
    }
}
