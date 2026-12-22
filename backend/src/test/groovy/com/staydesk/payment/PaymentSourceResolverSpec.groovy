package com.staydesk.payment

import com.staydesk.exception.CardPresentRecordOnlyDisabledException
import com.staydesk.exception.PosDeviceNotFoundException
import com.staydesk.model.PosDevice
import com.staydesk.provider.ProviderFactory
import com.staydesk.repository.PosDeviceRepository
import spock.lang.Specification

import java.time.LocalDateTime

class PaymentSourceResolverSpec extends Specification {

    ProviderFactory providerFactory = Mock()
    PosDeviceRepository posDeviceRepository = Mock()

    PaymentSourceResolver resolver = new PaymentSourceResolver(providerFactory, posDeviceRepository)

    def setup() {
        providerFactory.getPaymentProviderName() >> "authorizenet"
        providerFactory.getCardPresentProviderName() >> "elavon_cpi"
    }

    def "a card resolves to the online payment provider and its token"() {
        expect:
        resolver.resolve(new PaymentSource.Card("tok-1")) == new PaymentSourceResolver.ResolvedPayment("authorizenet", "tok-1")
    }

    def "a terminal with a device resolves to the card-present provider and that device"() {
        given:
        posDeviceRepository.findById(6) >> Optional.of(new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now()))

        expect:
        resolver.resolve(new PaymentSource.Terminal(6)) == new PaymentSourceResolver.ResolvedPayment("elavon_cpi", "dev-token-1")
    }

    def "a terminal with no device falls back to record-only when it's enabled"() {
        given:
        providerFactory.isCardPresentRecordOnly() >> true

        expect:
        resolver.resolve(new PaymentSource.Terminal(null)).token() == "no-device-record-only"
    }

    def "a terminal with no device is refused when record-only is off"() {
        given:
        providerFactory.isCardPresentRecordOnly() >> false

        when:
        resolver.resolve(new PaymentSource.Terminal(null))

        then:
        thrown(CardPresentRecordOnlyDisabledException)
    }

    def "an unknown terminal device is refused"() {
        given:
        posDeviceRepository.findById(99) >> Optional.empty()

        when:
        resolver.resolve(new PaymentSource.Terminal(99))

        then:
        thrown(PosDeviceNotFoundException)
    }

    def "a card on file isn't resolved to a token"() {
        when:
        resolver.resolve(new PaymentSource.CardOnFile())

        then:
        thrown(IllegalArgumentException)
    }
}
