package com.staydesk.controller;

import com.staydesk.feature.Feature;
import com.staydesk.feature.FeatureFlags;
import com.staydesk.model.FeatureFlagsResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which features are on, so the app can show or hide them. Also served under /public, because the
 * public Welcome and booking pages need it before anyone signs in; it's only on/off values.
 */
@RestController
public class FeatureFlagsController {

    private final FeatureFlags featureFlags;

    public FeatureFlagsController(FeatureFlags featureFlags) {
        this.featureFlags = featureFlags;
    }

    @GetMapping({"/feature-flags", "/public/feature-flags"})
    public FeatureFlagsResponse getFeatureFlags() {
        return new FeatureFlagsResponse(
                featureFlags.isEnabled(Feature.MULTI_ROOM_BOOKING),
                featureFlags.isEnabled(Feature.ONLINE_BOOKING),
                featureFlags.isEnabled(Feature.REMOTE_CHECKIN),
                featureFlags.isEnabled(Feature.QUICKBOOKS_PAYROLL),
                featureFlags.isEnabled(Feature.WELCOME_PAGE),
                featureFlags.isEnabled(Feature.INVENTORY),
                featureFlags.isEnabled(Feature.HOUSEKEEPING));
    }
}
