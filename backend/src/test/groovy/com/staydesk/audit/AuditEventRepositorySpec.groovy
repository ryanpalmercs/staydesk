package com.staydesk.audit

import com.fasterxml.jackson.databind.ObjectMapper
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

/** audit_events against a real schema (#507). Skipped when Docker isn't running; CI runs it. */
@Requires({ DockerClientFactory.instance().isDockerAvailable() })
class AuditEventRepositorySpec extends Specification {

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
    @Shared JdbcTemplate jdbc
    @Shared AuditEventRepository repository

    def setupSpec() {
        postgres.start()
        def dataSource = new DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
        jdbc = new JdbcTemplate(dataSource)
        repository = new AuditEventRepository(jdbc, new ObjectMapper())
    }

    def cleanupSpec() {
        postgres.stop()
    }

    private UUID employee(String username) {
        def id = UUID.randomUUID()
        jdbc.update("INSERT INTO accounts (id, kind) VALUES (?, 'EMPLOYEE')", id)
        jdbc.update("""INSERT INTO employees (id, first_name, last_name, email, email_hash, username, employee_type_id, pay_rate, hire_date, active)
                       VALUES (?, 'x', 'y', ?, ?, ?, (SELECT MIN(id) FROM employee_types), 10, DATE '2026-01-01', TRUE)""",
                id, username + "@example.com", UUID.randomUUID().toString(), username)
        id
    }

    def "a reservation's history has its own events and its folio's unassigned events, oldest first, with who approved"() {
        given:
        def manager = employee("manager1")
        def frontDesk = employee("frontdesk")
        int approval = jdbc.queryForObject("""INSERT INTO manager_approvals (action, reservation_id, folio_id, requester_employee_id, approver_employee_id, amount)
                                              VALUES ('SHORTEN_STAY', NULL, NULL, ?, ?, 105.00) RETURNING id""", Integer, frontDesk, manager)
        def booked = new AuditEvent(AuditAction.BOOKED, "RESERVATION", "501", 501, 901, null, null, [channel: "PHONE"])
        def extra = AuditEvent.folio(AuditAction.EXTRA_ADDED, 901).withAmount(25.00).withDetail("extraId", 3)
        def shortened = new AuditEvent(AuditAction.SHORTENED, "RESERVATION", "501", 501, 901, 105.00, approval, [:])
        def otherRoom = new AuditEvent(AuditAction.BOOKED, "RESERVATION", "502", 502, 901, null, null, [:])

        repository.insert(booked, frontDesk, "frontdesk")
        repository.insert(extra, frontDesk, "frontdesk")
        repository.insert(shortened, frontDesk, "frontdesk")
        repository.insert(otherRoom, frontDesk, "frontdesk")

        when:
        def history = repository.findForReservation(501, 901)

        then: "the other room's booking on the shared folio isn't this reservation's"
        history*.action() == [AuditAction.BOOKED, AuditAction.EXTRA_ADDED, AuditAction.SHORTENED]
        history*.actorName() == ["frontdesk", "frontdesk", "frontdesk"]
        history[0].details() == [channel: "PHONE"]
        history[1].amount() == 25.00
        history[2].approverName() == "manager1"
        history[0].approverName() == null
    }

    def "an event with no details reads back with empty details"() {
        given:
        repository.insert(AuditEvent.of(AuditAction.PIN_LOCKED_OUT, "USERNAME", "frontdesk"), null, "Not signed in")

        expect:
        jdbc.queryForObject("SELECT details IS NULL FROM audit_events WHERE action = 'PIN_LOCKED_OUT'", Boolean)
    }
}
