package com.staydesk.audit

import com.staydesk.model.Account
import com.staydesk.model.EncryptedString
import com.staydesk.model.Employee
import com.staydesk.model.Reservation
import com.staydesk.model.Rate
import com.staydesk.repository.AccountRepository
import com.staydesk.repository.EmployeeRepository
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import spock.lang.Specification

import java.time.LocalDate
import java.time.LocalDateTime

class AuditServiceSpec extends Specification {

    static final UUID STAFF_ID = UUID.fromString("00000000-0000-0000-0000-0000000000fd")

    AuditEventRepository auditEventRepository = Mock()
    EmployeeRepository employeeRepository = Mock()
    AccountRepository accountRepository = Mock()
    AuditService audit = new AuditService(auditEventRepository, employeeRepository, accountRepository)

    def cleanup() {
        SecurityContextHolder.clearContext()
        RequestContextHolder.resetRequestAttributes()
    }

    private static void signInAs(UUID id) {
        def jwt = Jwt.withTokenValue("token").header("alg", "none").subject(id.toString()).build()
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt))
    }

    private static Reservation reservation() {
        new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13), Reservation.ReservationStatus.CONFIRMED,
                null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false, LocalDateTime.now(), LocalDateTime.now(), "123456", null)
    }

    private static Employee employee(String username) {
        new Employee(STAFF_ID, new EncryptedString("Pat"), new EncryptedString("Lee"), new EncryptedString("pat@example.com"), "hash",
                username, 1, BigDecimal.TEN, LocalDate.of(2026, 1, 1), true, null, null, false, LocalDateTime.now(),
                LocalDateTime.now(), null, null)
    }

    def "a signed-in employee is recorded by id and username"() {
        given:
        signInAs(STAFF_ID)
        employeeRepository.findById(STAFF_ID) >> Optional.of(employee("frontdesk"))
        def event = AuditEvent.reservation(AuditAction.CANCELLED, reservation())

        when:
        audit.record(event)

        then:
        1 * auditEventRepository.insert(event, STAFF_ID, "frontdesk")
    }

    def "a system admin with no employee record is recorded by display name"() {
        given:
        signInAs(STAFF_ID)
        employeeRepository.findById(STAFF_ID) >> Optional.empty()
        accountRepository.findById(STAFF_ID) >> Optional.of(new Account(STAFF_ID, Account.AccountKind.SYSTEM_ADMIN, "Ryan", true,
                LocalDateTime.now(), LocalDateTime.now(), null))

        when:
        audit.record(AuditEvent.folio(AuditAction.CHARGED, 9))

        then:
        1 * auditEventRepository.insert(_, STAFF_ID, "Ryan")
    }

    def "a request with no one signed in (an online booking, a failed login) is recorded as not signed in"() {
        given:
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))

        when:
        audit.record(AuditEvent.reservation(AuditAction.BOOKED, reservation()))

        then:
        1 * auditEventRepository.insert(_, null, "Not signed in")
    }

    def "a scheduled job, with no request at all, is recorded as the system"() {
        when:
        audit.record(AuditEvent.reservation(AuditAction.NO_SHOW, reservation()))

        then:
        1 * auditEventRepository.insert(_, null, "System")
    }

    def "an event for a reservation carries its folio for lookup, and details build up without losing earlier ones"() {
        when:
        def event = AuditEvent.reservation(AuditAction.SHORTENED, reservation()).withAmount(105.00).withApproval(4)
                              .withDetail("a", 1).withDetail("b", 2)

        then:
        event.reservationId() == 1
        event.folioId() == 9
        event.entityType() == "RESERVATION"
        event.amount() == 105.00
        event.managerApprovalId() == 4
        event.details() == [a: 1, b: 2]
    }
}
