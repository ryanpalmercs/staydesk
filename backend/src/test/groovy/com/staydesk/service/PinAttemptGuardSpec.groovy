package com.staydesk.service

import com.staydesk.repository.PinAttemptRepository
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class PinAttemptGuardSpec extends Specification {

    static final Instant NOW = Instant.parse("2026-12-31T18:00:00Z")

    PinAttemptRepository pinAttemptRepository = Mock()
    PinAttemptGuard guard = new PinAttemptGuard(pinAttemptRepository, Clock.fixed(NOW, ZoneOffset.UTC))

    def "failures are counted per username, ignoring case and spaces, in a 15-minute window"() {
        when:
        guard.recordFailure("  Manager1 ")

        then:
        1 * pinAttemptRepository.recordFailure("manager1", NOW, NOW.minusSeconds(15 * 60)) >> 1
        0 * pinAttemptRepository.lockUntil(*_)
    }

    def "the fifth failure in the window locks the username out for 15 minutes"() {
        when:
        guard.recordFailure("manager1")

        then:
        1 * pinAttemptRepository.recordFailure("manager1", _, _) >> 5
        1 * pinAttemptRepository.lockUntil("manager1", NOW.plusSeconds(15 * 60))
    }

    def "a success clears the count"() {
        when:
        guard.recordSuccess("Manager1")

        then:
        1 * pinAttemptRepository.clear("manager1")
    }

    def "a username is locked while its lockout hasn't passed"() {
        given:
        pinAttemptRepository.isLocked("manager1", NOW) >> true

        expect:
        guard.isLocked("MANAGER1")
        !guard.isLocked("someone-else")
    }
}
