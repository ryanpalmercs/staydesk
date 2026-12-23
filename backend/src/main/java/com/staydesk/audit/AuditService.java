package com.staydesk.audit;

import com.staydesk.model.Account;
import com.staydesk.model.Employee;
import com.staydesk.repository.AccountRepository;
import com.staydesk.repository.EmployeeRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.List;
import java.util.UUID;

/**
 * Records who did what (#507). Services call {@link #record} at each action; the actor comes from
 * the signed-in user, so callers can't forget or fake it:
 * <ul>
 *     <li>a staff member signed in: their username (or a system admin's display name)</li>
 *     <li>a request with no one signed in (online booking, remote check-in, a failed login): {@value #NOT_SIGNED_IN}</li>
 *     <li>no request at all (scheduled jobs such as no-show detection): {@value #SYSTEM}</li>
 * </ul>
 * Events are written in the caller's transaction, so an action that's rolled back leaves no event.
 */
@Service
public class AuditService {

    static final String NOT_SIGNED_IN = "Not signed in";
    static final String SYSTEM = "System";

    private final AuditEventRepository auditEventRepository;
    private final EmployeeRepository employeeRepository;
    private final AccountRepository accountRepository;

    public AuditService(AuditEventRepository auditEventRepository, EmployeeRepository employeeRepository,
                        AccountRepository accountRepository) {
        this.auditEventRepository = auditEventRepository;
        this.employeeRepository = employeeRepository;
        this.accountRepository = accountRepository;
    }

    public void record(AuditEvent event) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication instanceof JwtAuthenticationToken jwt) {
            UUID accountId = UUID.fromString(jwt.getName());
            auditEventRepository.insert(event, accountId, nameOf(accountId));
        } else {
            auditEventRepository.insert(event, null, RequestContextHolder.getRequestAttributes() != null ? NOT_SIGNED_IN : SYSTEM);
        }
    }

    public List<AuditEntry> historyForReservation(int reservationId, Integer folioId) {
        return auditEventRepository.findForReservation(reservationId, folioId);
    }

    private String nameOf(UUID accountId) {
        return employeeRepository.findById(accountId)
                                 .map(Employee::username)
                                 .or(() -> accountRepository.findById(accountId).map(Account::displayName))
                                 .filter(name -> name != null && !name.isBlank())
                                 .orElse("Unknown user");
    }
}
