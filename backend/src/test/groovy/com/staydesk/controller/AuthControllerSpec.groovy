package com.staydesk.controller

import com.staydesk.model.EncryptedString
import com.staydesk.model.Employee
import com.staydesk.model.request.EmployeeLoginRequest
import com.staydesk.repository.EmployeeRepository
import com.staydesk.service.PinAttemptGuard
import com.staydesk.service.StaffDoorAccessService
import com.staydesk.service.SupabaseAdminClient
import org.springframework.http.HttpStatus
import spock.lang.Specification

import java.time.LocalDate
import java.time.LocalDateTime

class AuthControllerSpec extends Specification {

    EmployeeRepository employeeRepository = Mock()
    SupabaseAdminClient supabaseAdminClient = Mock()
    StaffDoorAccessService staffDoorAccessService = Mock()
    PinAttemptGuard pinAttemptGuard = Mock()

    AuthController controller = new AuthController(employeeRepository, supabaseAdminClient, staffDoorAccessService, pinAttemptGuard)

    private static Employee employee() {
        new Employee(UUID.randomUUID(), new EncryptedString("Pat"), new EncryptedString("Lee"), new EncryptedString("pat@example.com"), "hash",
                "frontdesk", 1, BigDecimal.TEN, LocalDate.of(2026, 1, 1), true, null, null, false, LocalDateTime.now(),
                LocalDateTime.now(), null, null)
    }

    def "a locked-out username gets the same 401 as a wrong PIN, without trying to sign in"() {
        given:
        pinAttemptGuard.isLocked("frontdesk") >> true

        when:
        def response = controller.login(new EmployeeLoginRequest("frontdesk", "1234"))

        then:
        response.statusCode == HttpStatus.UNAUTHORIZED
        0 * supabaseAdminClient._
        0 * employeeRepository._
    }

    def "a wrong PIN is counted and refused"() {
        given:
        employeeRepository.findByUsername("frontdesk") >> Optional.of(employee())
        supabaseAdminClient.signIn("pat@example.com", "0000") >> { throw new RuntimeException("Invalid login credentials") }

        when:
        def response = controller.login(new EmployeeLoginRequest("frontdesk", "0000"))

        then:
        response.statusCode == HttpStatus.UNAUTHORIZED
        1 * pinAttemptGuard.recordFailure("frontdesk")
        0 * pinAttemptGuard.recordSuccess(_)
    }

    def "an unknown username is counted too"() {
        given:
        employeeRepository.findByUsername("nobody") >> Optional.empty()

        when:
        def response = controller.login(new EmployeeLoginRequest("nobody", "1234"))

        then:
        response.statusCode == HttpStatus.UNAUTHORIZED
        1 * pinAttemptGuard.recordFailure("nobody")
    }

    def "a correct PIN signs in and clears the count"() {
        given:
        employeeRepository.findByUsername("frontdesk") >> Optional.of(employee())

        when:
        def response = controller.login(new EmployeeLoginRequest("frontdesk", "1234"))

        then:
        1 * supabaseAdminClient.signIn("pat@example.com", "1234") >> null
        1 * pinAttemptGuard.recordSuccess("frontdesk")
        0 * pinAttemptGuard.recordFailure(_)
        response.statusCode == HttpStatus.OK
    }
}
