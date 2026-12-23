package com.staydesk.config;

import com.staydesk.feature.FeatureFlags;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real SecurityConfig in front of stand-in endpoints, signed in as each role: who may change
 * reservations and folios (#532). The endpoints answer 200 to anything, so a 403 is the rules
 * refusing. A JUnit test rather than a Spock spec: Spock 2.3's Spring support predates Spring 6.
 */
@WebMvcTest(controllers = SecurityRulesTest.StandInEndpoints.class)
@Import({SecurityConfig.class, SecurityRulesTest.StandInEndpoints.class, SecurityRulesTest.Flags.class})
@TestPropertySource(properties = {
        "app.allowed-origins=http://localhost",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost/jwks"
})
class SecurityRulesTest {

    @Autowired
    private MockMvc mvc;

    /** Answers 200 to anything, so only the security rules decide. */
    @RestController
    static class StandInEndpoints {

        @RequestMapping({"/reservations", "/reservations/**", "/folios/**"})
        String ok() {
            return "ok";
        }
    }

    /** FeatureGateConfig is picked up as web configuration and needs the flags. */
    @TestConfiguration
    static class Flags {

        @Bean
        FeatureFlags featureFlags() {
            return FeatureFlags.with();
        }
    }

    private static Stream<Supplier<MockHttpServletRequestBuilder>> changes() {
        return Stream.of(
                () -> post("/reservations/1/check-in"),
                () -> post("/reservations/1/collect-payment"),
                () -> put("/reservations/1"),
                () -> post("/folios/9/items"));
    }

    private static Stream<Arguments> changesBy(String... roles) {
        return Stream.of(roles).flatMap(role -> changes().map(change -> Arguments.of(role, change)));
    }

    static Stream<Arguments> refusedChanges() {
        return changesBy("HOUSEKEEPING", "EMPLOYEE");
    }

    static Stream<Arguments> allowedChanges() {
        return changesBy("FRONT_DESK", "MANAGER", "ADMIN");
    }

    private static SimpleGrantedAuthority role(String role) {
        return new SimpleGrantedAuthority("ROLE_" + role);
    }

    @ParameterizedTest(name = "{0} can''t change reservations or folios")
    @MethodSource("refusedChanges")
    void housekeepingAndEmployeesCantChangeReservations(String who, Supplier<MockHttpServletRequestBuilder> change) throws Exception {
        mvc.perform(change.get().with(jwt().authorities(role(who)))).andExpect(status().isForbidden());
    }

    @ParameterizedTest(name = "{0} can change reservations and folios")
    @MethodSource("allowedChanges")
    void frontDeskAndUpCanChangeReservations(String who, Supplier<MockHttpServletRequestBuilder> change) throws Exception {
        mvc.perform(change.get().with(jwt().authorities(role(who)))).andExpect(status().isOk());
    }

    @Test
    void housekeepingCanStillReadReservationsForTheCalendar() throws Exception {
        mvc.perform(get("/reservations").with(jwt().authorities(role("HOUSEKEEPING")))).andExpect(status().isOk());
    }

    @Test
    void deletingAReservationIsStillForAdminsOnly() throws Exception {
        mvc.perform(delete("/reservations/1").with(jwt().authorities(role("MANAGER")))).andExpect(status().isForbidden());
        mvc.perform(delete("/reservations/1").with(jwt().authorities(role("ADMIN")))).andExpect(status().isOk());
    }

    @Test
    void settingALegalHoldIsStillForManagersAndAdmins() throws Exception {
        mvc.perform(post("/reservations/1/legal-hold").with(jwt().authorities(role("FRONT_DESK")))).andExpect(status().isForbidden());
        mvc.perform(post("/reservations/1/legal-hold").with(jwt().authorities(role("MANAGER")))).andExpect(status().isOk());
    }

    @Test
    void signedOutIsRefused() throws Exception {
        mvc.perform(get("/reservations")).andExpect(status().isUnauthorized());
    }
}
