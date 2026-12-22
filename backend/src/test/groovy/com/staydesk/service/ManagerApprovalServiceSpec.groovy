package com.staydesk.service

import com.staydesk.exception.ManagerApprovalDeniedException
import com.staydesk.model.ContactInfo
import com.staydesk.model.EncryptedString
import com.staydesk.model.Employee
import com.staydesk.model.ManagerApprovalRecord
import com.staydesk.repository.EmployeeRepository
import com.staydesk.repository.ManagerApprovalRepository
import spock.lang.Specification
import spock.lang.Unroll

import java.time.LocalDate
import java.time.LocalDateTime

class ManagerApprovalServiceSpec extends Specification {

    static final UUID MANAGER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    static final UUID FRONT_DESK_ID = UUID.fromString("00000000-0000-0000-0000-0000000000fd")

    EmployeeRepository employeeRepository = Mock()
    SupabaseAdminClient supabaseAdminClient = Mock()
    ManagerApprovalRepository managerApprovalRepository = Mock()

    ManagerApprovalService service = new ManagerApprovalService(employeeRepository, supabaseAdminClient, managerApprovalRepository)

    def setup() {
        employeeRepository.existsById(FRONT_DESK_ID) >> true
    }

    private static Employee employee(boolean active = true) {
        new Employee(MANAGER_ID, new EncryptedString("Pat"), new EncryptedString("Lee"), new EncryptedString("pat@example.com"), "hash",
                "manager1", 1, BigDecimal.TEN, LocalDate.of(2026, 1, 1), active, null, null, false, LocalDateTime.now(),
                LocalDateTime.now(), null, null)
    }

    @Unroll
    def "approves an active #role with the right PIN"() {
        given:
        employeeRepository.findByUsername("manager1") >> Optional.of(employee())
        supabaseAdminClient.verifyCredentials("pat@example.com", "1234") >> Optional.of(role)

        when:
        def approval = service.approve(FRONT_DESK_ID, "manager1", "1234")

        then:
        approval.approverEmployeeId() == MANAGER_ID
        approval.approverUsername() == "manager1"

        where:
        role << ["ADMIN", "MANAGER"]
    }

    @Unroll
    def "denies approval when #reason"() {
        given:
        employeeRepository.findByUsername("manager1") >> found
        supabaseAdminClient.verifyCredentials(_, _) >> verified

        when:
        service.approve(FRONT_DESK_ID, username, pin)

        then:
        thrown(ManagerApprovalDeniedException)

        where:
        reason                          | username   | pin    | found                         | verified
        "the username is blank"         | " "        | "1234" | Optional.of(employee())       | Optional.of("MANAGER")
        "the PIN is blank"              | "manager1" | ""     | Optional.of(employee())       | Optional.of("MANAGER")
        "there's no such employee"      | "manager1" | "1234" | Optional.empty()              | Optional.of("MANAGER")
        "the employee is inactive"      | "manager1" | "1234" | Optional.of(employee(false))  | Optional.of("MANAGER")
        "the PIN is wrong"              | "manager1" | "9999" | Optional.of(employee())       | Optional.empty()
        "the employee isn't a manager"  | "manager1" | "1234" | Optional.of(employee())       | Optional.of("FRONT_DESK")
        "the account has no role"       | "manager1" | "1234" | Optional.of(employee())       | Optional.empty()
    }

    def "record saves who asked, who approved, and what it did"() {
        given:
        def approval = new ManagerApprovalService.ManagerApproval(MANAGER_ID, "manager1")

        when:
        service.record(approval, FRONT_DESK_ID, ManagerApprovalRecord.SHORTEN_STAY, 1, 9, BigDecimal.valueOf(105), "Checkout 2026-07-13 -> 2026-07-12")

        then:
        1 * managerApprovalRepository.save({ ManagerApprovalRecord r ->
            r.action() == "SHORTEN_STAY" && r.reservationId() == 1 && r.folioId() == 9 && r.requesterEmployeeId() == FRONT_DESK_ID && r.approverEmployeeId() == MANAGER_ID &&
                    r.amount() == BigDecimal.valueOf(105)
        })
    }

    def "denies approval when the requester isn't an employee, such as a system admin"() {
        given:
        def systemAdmin = UUID.fromString("00000000-0000-0000-0000-00000000005a")
        employeeRepository.existsById(systemAdmin) >> false
        employeeRepository.findByUsername("manager1") >> Optional.of(employee())
        supabaseAdminClient.verifyCredentials(_, _) >> Optional.of("MANAGER")

        when:
        service.approve(systemAdmin, "manager1", "1234")

        then:
        thrown(ManagerApprovalDeniedException)
        0 * supabaseAdminClient.verifyCredentials(*_)
    }
}
