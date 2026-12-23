package com.staydesk.feature

import com.staydesk.controller.HousekeepingController
import com.staydesk.controller.InventoryController
import com.staydesk.controller.PayrollSyncController
import com.staydesk.controller.PublicBookingController
import com.staydesk.controller.QuickBooksConnectController
import com.staydesk.controller.RemoteCheckInController
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.method.HandlerMethod
import spock.lang.Specification
import spock.lang.Unroll

class FeatureGateInterceptorSpec extends Specification {

    @RequiresFeature(Feature.ONLINE_BOOKING)
    static class BookingEndpoints {
        void book() {}

        @RequiresFeature([Feature.ONLINE_BOOKING, Feature.WELCOME_PAGE])
        void roomTypes() {}
    }

    static class UngatedEndpoints {
        void anything() {}
    }

    private static HandlerMethod handler(Class<?> type, String method) {
        new HandlerMethod(type.getDeclaredConstructor().newInstance(), type.getDeclaredMethod(method))
    }

    private static Map gate(FeatureFlags flags, HandlerMethod handler) {
        def response = new MockHttpServletResponse()
        boolean proceeds = new FeatureGateInterceptor(flags).preHandle(new MockHttpServletRequest(), response, handler)
        [proceeds: proceeds, status: response.status]
    }

    def "a turned-off feature's endpoint answers 404 and goes no further"() {
        expect:
        gate(FeatureFlags.with(), handler(BookingEndpoints, 'book')) == [proceeds: false, status: 404]
    }

    def "a turned-on feature's endpoint goes through"() {
        expect:
        gate(FeatureFlags.with(Feature.ONLINE_BOOKING), handler(BookingEndpoints, 'book')).proceeds
    }

    @Unroll
    def "an endpoint shared by two features is open when #on is on"() {
        expect:
        gate(FeatureFlags.with(on), handler(BookingEndpoints, 'roomTypes')).proceeds

        where:
        on << [Feature.ONLINE_BOOKING, Feature.WELCOME_PAGE]
    }

    def "the method's annotation replaces the class's"() {
        expect: "room types stay open for the Welcome page while booking is off"
        gate(FeatureFlags.with(Feature.WELCOME_PAGE), handler(BookingEndpoints, 'roomTypes')).proceeds
        !gate(FeatureFlags.with(Feature.WELCOME_PAGE), handler(BookingEndpoints, 'book')).proceeds
    }

    def "endpoints without a feature are never gated"() {
        expect:
        gate(FeatureFlags.with(), handler(UngatedEndpoints, 'anything')).proceeds
        new FeatureGateInterceptor(FeatureFlags.with()).preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object())
    }

    @Unroll
    def "#controller.simpleName is hidden behind #feature"() {
        expect:
        controller.getAnnotation(RequiresFeature).value() as List == [feature]

        where:
        controller                  | feature
        PublicBookingController     | Feature.ONLINE_BOOKING
        RemoteCheckInController     | Feature.REMOTE_CHECKIN
        QuickBooksConnectController | Feature.QUICKBOOKS_PAYROLL
        PayrollSyncController       | Feature.QUICKBOOKS_PAYROLL
        InventoryController         | Feature.INVENTORY
        HousekeepingController      | Feature.HOUSEKEEPING
    }

    @Unroll
    def "public #method stays open for the Welcome page"() {
        expect:
        PublicBookingController.declaredMethods.find { it.name == method }.getAnnotation(RequiresFeature).value() as Set ==
                [Feature.ONLINE_BOOKING, Feature.WELCOME_PAGE] as Set

        where:
        method << ['getRoomTypes', 'getRates']
    }

    def "every flag is off unless its env var says true"() {
        given:
        def flags = new FeatureFlags(false, false, false, false, false, false, false)

        expect:
        Feature.values().every { !flags.isEnabled(it) }
    }

    def "Spring builds the flags from their env vars, each off unless set to true"() {
        expect:
        new ApplicationContextRunner()
                .withUserConfiguration(FeatureFlags)
                .withPropertyValues("INVENTORY_ENABLED=true", "WELCOME_PAGE_ENABLED=false")
                .run { context ->
                    def flags = context.getBean(FeatureFlags)
                    assert flags.isEnabled(Feature.INVENTORY)
                    assert (Feature.values() - Feature.INVENTORY).every { !flags.isEnabled(it) }
                }
    }
}
