package com.staydesk.payment;

import com.staydesk.exception.CardPresentRecordOnlyDisabledException;
import com.staydesk.exception.PosDeviceNotFoundException;
import com.staydesk.provider.ProviderFactory;
import com.staydesk.repository.PosDeviceRepository;
import org.springframework.stereotype.Component;

/**
 * Turns a {@link PaymentSource} into the provider and token to charge. This was copied into six
 * methods before.
 */
@Component
public class PaymentSourceResolver {

    static final String RECORD_ONLY_TOKEN = "no-device-record-only";

    private final ProviderFactory providerFactory;
    private final PosDeviceRepository posDeviceRepository;

    public PaymentSourceResolver(ProviderFactory providerFactory, PosDeviceRepository posDeviceRepository) {
        this.providerFactory = providerFactory;
        this.posDeviceRepository = posDeviceRepository;
    }

    public record ResolvedPayment(String providerName, String token) {
    }

    /** Card-on-file isn't resolved here: it's charged through the saved credential instead. */
    public ResolvedPayment resolve(PaymentSource source) {
        return switch (source) {
            case PaymentSource.Card card -> new ResolvedPayment(providerFactory.getPaymentProviderName(), card.paymentMethodId());
            case PaymentSource.Terminal terminal -> new ResolvedPayment(providerFactory.getCardPresentProviderName(), terminalToken(terminal));
            case PaymentSource.CardOnFile cardOnFile ->
                    throw new IllegalArgumentException("A card on file is charged through its saved credential");
        };
    }

    private String terminalToken(PaymentSource.Terminal terminal) {
        if (terminal.posDeviceId() != null) {
            return posDeviceRepository.findById(terminal.posDeviceId())
                                      .orElseThrow(PosDeviceNotFoundException::new)
                                      .deviceId();
        }

        if (providerFactory.isCardPresentRecordOnly()) {
            return RECORD_ONLY_TOKEN;
        }

        throw new CardPresentRecordOnlyDisabledException();
    }
}
