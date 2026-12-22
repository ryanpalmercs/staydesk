package com.staydesk.model.request

import com.staydesk.payment.PaymentSource
import jakarta.validation.Validation
import spock.lang.Specification
import spock.lang.Unroll

class PaymentSourceRequestSpec extends Specification {

    def validator = Validation.buildDefaultValidatorFactory().validator

    def "each type becomes the matching payment source"() {
        expect:
        new PaymentSourceRequest(PaymentSourceRequest.Type.CARD, "tok-1", null).toPaymentSource() == new PaymentSource.Card("tok-1")
        new PaymentSourceRequest(PaymentSourceRequest.Type.TERMINAL, null, 6).toPaymentSource() == new PaymentSource.Terminal(6)
        new PaymentSourceRequest(PaymentSourceRequest.Type.TERMINAL, null, null).toPaymentSource() == new PaymentSource.Terminal(null)
        new PaymentSourceRequest(PaymentSourceRequest.Type.CARD_ON_FILE, null, null).toPaymentSource() == new PaymentSource.CardOnFile()
    }

    @Unroll
    def "a card payment without a token is invalid (#token)"() {
        expect:
        !validator.validate(new PaymentSourceRequest(PaymentSourceRequest.Type.CARD, token, null)).isEmpty()

        where:
        token << [null, "", " "]
    }

    def "a terminal payment with no device is valid (record-only)"() {
        expect:
        validator.validate(new PaymentSourceRequest(PaymentSourceRequest.Type.TERMINAL, null, null)).isEmpty()
    }

    def "a missing type is invalid"() {
        expect:
        !validator.validate(new PaymentSourceRequest(null, "tok-1", null)).isEmpty()
    }
}
