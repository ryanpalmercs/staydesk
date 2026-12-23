package com.staydesk.service;

import com.staydesk.exception.ManagerApprovalDeniedException;
import com.staydesk.model.AuthRole;
import com.staydesk.model.Employee;
import com.staydesk.model.ManagerApprovalRecord;
import com.staydesk.repository.EmployeeRepository;
import com.staydesk.repository.ManagerApprovalRepository;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Lets a manager approve an action on the spot with their username and PIN, without signing the
 * front desk out. Approval is synchronous: the action either happens right then with the manager
 * recorded, or not at all (see #485's design).
 */
@Service
public class ManagerApprovalService {

    private static final Set<String> APPROVER_ROLES = Set.of(AuthRole.ADMIN.name(), AuthRole.MANAGER.name());

    private final EmployeeRepository employeeRepository;
    private final SupabaseAdminClient supabaseAdminClient;
    private final ManagerApprovalRepository managerApprovalRepository;
    private final PinAttemptGuard pinAttemptGuard;

    public ManagerApprovalService(EmployeeRepository employeeRepository, SupabaseAdminClient supabaseAdminClient,
                                  ManagerApprovalRepository managerApprovalRepository, PinAttemptGuard pinAttemptGuard) {
        this.employeeRepository = employeeRepository;
        this.supabaseAdminClient = supabaseAdminClient;
        this.managerApprovalRepository = managerApprovalRepository;
        this.pinAttemptGuard = pinAttemptGuard;
    }

    public record ManagerApproval(UUID approverEmployeeId, String approverUsername) {
    }

    /**
     * Verifies the request comes from a signed-in employee (system admins don't request
     * approvals), that the approver is an active employee with the ADMIN or MANAGER role, and that
     * the PIN is theirs. Every failure throws the same {@link ManagerApprovalDeniedException}.
     */
    public ManagerApproval approve(UUID requesterEmployeeId, String username, String pin) {
        if (username == null || username.isBlank() || pin == null || pin.isBlank()) {
            throw new ManagerApprovalDeniedException();
        }

        if (requesterEmployeeId == null || !employeeRepository.existsById(requesterEmployeeId)) {
            throw new ManagerApprovalDeniedException();
        }

        // Locked out after too many wrong PINs: the same refusal as a wrong PIN (#508).
        if (pinAttemptGuard.isLocked(username)) {
            throw new ManagerApprovalDeniedException();
        }

        Optional<Employee> found = employeeRepository.findByUsername(username.trim()).filter(Employee::active);

        if (found.isEmpty()) {
            pinAttemptGuard.recordFailure(username);
            throw new ManagerApprovalDeniedException();
        }

        Employee approver = found.get();
        Optional<String> verifiedRole = supabaseAdminClient.verifyCredentials(approver.email().value(), pin);

        if (verifiedRole.isEmpty()) {
            pinAttemptGuard.recordFailure(username);
            throw new ManagerApprovalDeniedException();
        }

        // The PIN was right, even if this person can't approve, so it doesn't count as a guess.
        pinAttemptGuard.recordSuccess(username);
        String role = verifiedRole.get();

        if (!APPROVER_ROLES.contains(role)) {
            throw new ManagerApprovalDeniedException();
        }

        return new ManagerApproval(approver.id(), approver.username());
    }

    /** Records the approval: who asked for the action, which manager approved it, and what it did. */
    public ManagerApprovalRecord record(ManagerApproval approval, UUID requesterEmployeeId, String action, @Nullable Integer reservationId,
                                        @Nullable Integer folioId, @Nullable BigDecimal amount, @Nullable String details) {
        return managerApprovalRepository.save(new ManagerApprovalRecord(0, action, reservationId, folioId,
                requesterEmployeeId, approval.approverEmployeeId(), amount, details, LocalDateTime.now()));
    }
}
