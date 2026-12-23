package com.staydesk.payment;

import com.staydesk.provider.ProviderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * Money the guest paid outside the system (cash, a standalone terminal, a stay kept on paper).
 * The payment is recorded with this provider so it counts toward the stay; nothing here ever
 * reaches a card. A refund is recorded as given, because staff hand the money back themselves.
 * Charging through it isn't possible.
 */
@Service(ProviderFactory.PAID_OUTSIDE_SYSTEM_PROVIDER)
public class OutsideSystemPaymentProvider implements PaymentProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(OutsideSystemPaymentProvider.class);

    @Override
    public AuthResult authorize(BigDecimal amount, String token, String description, String customerEmail, Integer folioPaymentId) {
        throw new UnsupportedOperationException("Payments made outside the system can't be charged through it");
    }

    @Override
    public AuthResult sale(BigDecimal amount, String token, String description, String customerEmail, Integer folioPaymentId) {
        throw new UnsupportedOperationException("Payments made outside the system can't be charged through it");
    }

    @Override
    public CaptureResult capture(String authId, BigDecimal amount, Integer folioPaymentId) {
        throw new UnsupportedOperationException("Payments made outside the system have nothing to capture");
    }

    @Override
    public VoidResult void_(String authId, Integer folioPaymentId) {
        return new VoidResult(true, authId, null);
    }

    @Override
    public RefundResult refund(String transactionId, BigDecimal amount, String cardLast4, Integer folioPaymentId) {
        LOGGER.info("Recording a refund of {} on outside-the-system payment {}; staff hand it back", amount, transactionId);
        return new RefundResult(true, transactionId, null);
    }

    @Override
    public ReusableCredentialResult createReusableCredential(String authorizationTransactionId, String customerReferenceId) {
        throw new UnsupportedOperationException("Payments made outside the system have no card to keep on file");
    }

    @Override
    public AuthResult chargeStoredCredential(BigDecimal amount, String providerCustomerId, String providerToken, String description,
                                             String customerEmail, Integer folioPaymentId) {
        throw new UnsupportedOperationException("Payments made outside the system can't be charged through it");
    }

    @Override
    public void revokeReusableCredential(String providerCustomerId, String providerToken) {
        // No card on file.
    }
}
