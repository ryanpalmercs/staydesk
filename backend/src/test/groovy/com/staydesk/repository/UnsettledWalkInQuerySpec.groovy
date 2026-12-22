package com.staydesk.repository

import org.flywaydb.core.Flyway
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

/**
 * Runs ReservationRepository.findUnsettledWalkIn's SQL (read straight off its @Query) against a
 * real schema. It decides which bookings show "Payment needed", and must agree with
 * PaymentService.amountPaid: room payments and extension/extra charges count, incident charges
 * and uncaptured holds don't. Skipped when Docker isn't running; CI always runs it.
 */
@Requires({ DockerClientFactory.instance().isDockerAvailable() })
class UnsettledWalkInQuerySpec extends Specification {

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
    @Shared JdbcTemplate jdbc
    @Shared int roomType

    def setupSpec() {
        postgres.start()
        def dataSource = new DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
        jdbc = new JdbcTemplate(dataSource)
        roomType = jdbc.queryForObject("INSERT INTO room_types (name) VALUES ('QUEEN') RETURNING id", Integer)
    }

    def cleanupSpec() {
        postgres.stop()
    }

    private static String sql() {
        ReservationRepository.getMethod('findUnsettledWalkIn').getAnnotation(Query).value()
    }

    private int walkIn(BigDecimal folioTotal, String status = 'CONFIRMED', String channel = 'WALK_IN') {
        int folio = jdbc.queryForObject("INSERT INTO folios (status, total) VALUES ('OPEN', ?) RETURNING id", Integer, folioTotal)
        jdbc.queryForObject("""INSERT INTO reservations (folio_id, room_type_id, guest_count, status, channel, check_in_date, check_out_date)
                               VALUES (?, ?, 1, ?, ?, DATE '2027-01-05', DATE '2027-01-08') RETURNING folio_id""",
                Integer, folio, roomType, status, channel)
    }

    private int pay(int folio, String kind, String status, BigDecimal captured) {
        jdbc.queryForObject("""INSERT INTO folio_payments (folio_id, kind, provider, stripe_payment_intent_id, status, authorized_amount, captured_amount)
                               VALUES (?, ?, 'authorizenet', ?, ?, ?, ?) RETURNING id""",
                Integer, folio, kind, UUID.randomUUID().toString(), status, captured ?: 240.00, captured)
    }

    private List<Integer> unsettledFolios() {
        jdbc.queryForList(sql()).collect { it.folio_id as Integer }
    }

    def "a booked walk-in shows as needing payment until what's been paid covers its folio"() {
        given:
        int unpaid = walkIn(240.00)
        int partlyPaid = walkIn(240.00)
        pay(partlyPaid, 'ROOM', 'CAPTURED', 100.00)
        int paid = walkIn(240.00)
        pay(paid, 'ROOM', 'CAPTURED', 240.00)
        int paidWithExtension = walkIn(300.00)
        pay(paidWithExtension, 'ROOM', 'CAPTURED', 240.00)
        pay(paidWithExtension, 'INCIDENT_CHARGE', 'CAPTURED', 60.00)
        int onlyAHold = walkIn(240.00)
        pay(onlyAHold, 'ROOM', 'REQUIRES_CAPTURE', null)
        int refundedBack = walkIn(240.00)
        pay(refundedBack, 'ROOM', 'PARTIALLY_REFUNDED', 40.00)

        expect:
        def unsettled = unsettledFolios()
        unsettled.containsAll([unpaid, partlyPaid, onlyAHold, refundedBack])
        !unsettled.contains(paid)
        !unsettled.contains(paidWithExtension)
    }

    def "a payment for an incident charge doesn't count toward the stay"() {
        given:
        int folio = walkIn(240.00)
        int incidentPayment = pay(folio, 'INCIDENT_CHARGE', 'CAPTURED', 240.00)
        def account = UUID.randomUUID()
        jdbc.update("INSERT INTO accounts (id, kind) VALUES (?, 'EMPLOYEE')", account)
        int credential = jdbc.queryForObject("""INSERT INTO reusable_payment_credentials (folio_id, reservation_id, provider, provider_token)
                                                VALUES (?, (SELECT id FROM reservations WHERE folio_id = ?), 'authorizenet', 'tok') RETURNING id""",
                Integer, folio, folio)
        jdbc.update("""INSERT INTO incident_charge_requests (folio_id, reusable_payment_credential_id, amount, reason, requested_by, status, folio_payment_id)
                       VALUES (?, ?, 240.00, 'Smoking in room', ?, 'APPROVED', ?)""", folio, credential, account, incidentPayment)

        expect:
        unsettledFolios().contains(folio)
    }

    def "only booked walk-ins are listed"() {
        given:
        int phone = walkIn(240.00, 'CONFIRMED', 'PHONE')
        int checkedIn = walkIn(240.00, 'CHECKED_IN')

        expect:
        def unsettled = unsettledFolios()
        !unsettled.contains(phone)
        !unsettled.contains(checkedIn)
    }
}
