package com.staydesk.service;

import com.staydesk.repository.PinAttemptRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Limits guessing at employee PINs (#508). Failed attempts are counted per username, across
 * employee login and manager approval: after {@link #MAX_FAILURES} failures within
 * {@link #WINDOW}, that username is refused for {@link #LOCKOUT}, with the same error as a wrong
 * PIN, so a lockout doesn't reveal whether the username exists. A successful attempt clears the
 * count.
 * <p>
 * Each call commits on its own. Manager approval runs inside the edit's transaction, which a
 * refused PIN rolls back; the failure must still count.
 */
@Service
public class PinAttemptGuard {

    private static final Logger LOGGER = LoggerFactory.getLogger(PinAttemptGuard.class);

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration LOCKOUT = Duration.ofMinutes(15);

    private final PinAttemptRepository pinAttemptRepository;
    private final Clock clock;

    public PinAttemptGuard(PinAttemptRepository pinAttemptRepository, Clock clock) {
        this.pinAttemptRepository = pinAttemptRepository;
        this.clock = clock;
    }

    private static String key(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.US);
    }

    /** Whether this username is locked out right now. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public boolean isLocked(String username) {
        return pinAttemptRepository.isLocked(key(username), clock.instant());
    }

    /** Counts a failed attempt, locking the username out once it reaches the limit. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(String username) {
        Instant now = clock.instant();
        int failures = pinAttemptRepository.recordFailure(key(username), now, now.minus(WINDOW));

        if (failures >= MAX_FAILURES) {
            pinAttemptRepository.lockUntil(key(username), now.plus(LOCKOUT));
            LOGGER.warn("Locked out username '{}' for {} minutes after {} failed PIN attempts", key(username), LOCKOUT.toMinutes(),
                    failures);
        }
    }

    /** Clears the count after a correct PIN. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSuccess(String username) {
        pinAttemptRepository.clear(key(username));
    }
}
