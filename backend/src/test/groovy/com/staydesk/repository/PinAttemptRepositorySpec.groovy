package com.staydesk.repository

import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

/** PinAttemptRepository's SQL against a real schema (#508). Skipped when Docker isn't running. */
@Requires({ DockerClientFactory.instance().isDockerAvailable() })
class PinAttemptRepositorySpec extends Specification {

    static final Instant T0 = Instant.parse("2026-12-31T18:00:00Z")
    static final Duration WINDOW = Duration.ofMinutes(15)

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
    @Shared PinAttemptRepository repository
    @Shared JdbcTemplate jdbc

    def setupSpec() {
        postgres.start()
        def dataSource = new DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
        jdbc = new JdbcTemplate(dataSource)
        repository = new PinAttemptRepository(jdbc)
    }

    def cleanupSpec() {
        postgres.stop()
    }

    def setup() {
        jdbc.update("DELETE FROM pin_attempts")
    }

    private int fail(String username, Instant at) {
        repository.recordFailure(username, at, at.minus(WINDOW))
    }

    def "failures inside the window add up, per username"() {
        expect:
        fail("manager1", T0) == 1
        fail("manager1", T0.plusSeconds(60)) == 2
        fail("manager1", T0.plusSeconds(120)) == 3
        fail("frontdesk", T0.plusSeconds(120)) == 1
    }

    def "a failure after the window has passed starts counting again"() {
        given:
        fail("manager1", T0)
        fail("manager1", T0.plusSeconds(60))

        expect:
        fail("manager1", T0.plus(WINDOW).plusSeconds(1)) == 1
    }

    def "a lockout holds until it expires"() {
        given:
        fail("manager1", T0)
        repository.lockUntil("manager1", T0.plus(Duration.ofMinutes(15)))

        expect:
        repository.isLocked("manager1", T0.plusSeconds(60))
        !repository.isLocked("manager1", T0.plus(Duration.ofMinutes(15)).plusSeconds(1))
        !repository.isLocked("someone-else", T0)
    }

    def "clearing removes the count and any lockout"() {
        given:
        fail("manager1", T0)
        repository.lockUntil("manager1", T0.plus(Duration.ofMinutes(15)))

        when:
        repository.clear("manager1")

        then:
        !repository.isLocked("manager1", T0.plusSeconds(60))
        fail("manager1", T0.plusSeconds(60)) == 1
    }
}
