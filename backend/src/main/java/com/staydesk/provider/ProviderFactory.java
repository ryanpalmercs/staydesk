package com.staydesk.provider;

import com.staydesk.lock.LockProvider;
import com.staydesk.payment.PaymentProvider;
import com.staydesk.service.PropertySettingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class ProviderFactory {

    /**
     * Bean name of the record-only card-present stand-in (see payment.card-present.record-only).
     * A FolioPayment whose provider equals this never resulted in a real charge or hold, so
     * checkout can safely settle it automatically instead of prompting staff to capture it.
     */
    public static final String CARD_PRESENT_RECORD_ONLY_PROVIDER = "elavon_cpi_manual";

    /**
     * Bean name for money the guest paid outside the system: cash, a standalone terminal, or a
     * stay recorded on paper before it was entered. Nothing is ever charged or refunded through
     * it; refunds are only recorded, and staff hand the money back themselves.
     */
    public static final String PAID_OUTSIDE_SYSTEM_PROVIDER = "paid_outside_system";

    private final Map<String, PaymentProvider> paymentProviders;
    private final Map<String, LockProvider> lockProviders;
    private final PropertySettingsService propertySettingsService;
    private final boolean cardPresentRecordOnly;

    public ProviderFactory(Map<String, PaymentProvider> paymentProviders, Map<String, LockProvider> lockProviders,
                           PropertySettingsService propertySettingsService,
                           @Value("${payment.card-present.record-only:false}") boolean cardPresentRecordOnly) {
        this.paymentProviders = paymentProviders;
        this.lockProviders = lockProviders;
        this.propertySettingsService = propertySettingsService;
        this.cardPresentRecordOnly = cardPresentRecordOnly;
    }

    public PaymentProvider getPaymentProvider() {
        return resolve(paymentProviders, "payment_provider");
    }

    public LockProvider getLockProvider() {
        return resolve(lockProviders, "lock_provider");
    }

    public PaymentProvider getCardPresentProvider() {
        return getProvider(getCardPresentProviderName());
    }

    /**
     * Name of the bean to use for card-present (terminal) charges. Falls back to a
     * record-only stand-in while Elavon/Ingenico terminal credentials are unavailable;
     * see payment.card-present.record-only.
     */
    public String getCardPresentProviderName() {
        return cardPresentRecordOnly ? CARD_PRESENT_RECORD_ONLY_PROVIDER : "ingenico_terminal";
    }

    public boolean isCardPresentRecordOnly() {
        return cardPresentRecordOnly;
    }

    public PaymentProvider getProvider(String name) {
        PaymentProvider provider = paymentProviders.get(name);

        if (provider == null) {
            throw new IllegalStateException("No payment provider bean registered for " + name);
        }

        return provider;
    }

    public String getPaymentProviderName() {
        return propertySettingsService.getProperty("payment_provider").value();
    }

    private <T> T resolve(Map<String, T> providers, String settingName) {
        String name = propertySettingsService.getProperty(settingName).value();
        T provider = providers.get(name);

        if (provider == null) {
            throw new IllegalStateException("No provider bean registered for " + settingName + "=" + name);
        }

        return provider;
    }

}
