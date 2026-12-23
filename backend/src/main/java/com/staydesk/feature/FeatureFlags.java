package com.staydesk.feature;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;

/**
 * Which features are turned on. Each is an env var, off unless set to true, so a deploy never
 * turns anything on by itself. Everything that checks a feature reads it from here.
 */
@Component
public class FeatureFlags {

    private final Set<Feature> enabled;

    @Autowired
    public FeatureFlags(@Value("${ONLINE_BOOKING_ENABLED:false}") boolean onlineBooking,
                        @Value("${REMOTE_CHECKIN_ENABLED:false}") boolean remoteCheckIn,
                        @Value("${QUICKBOOKS_PAYROLL_ENABLED:false}") boolean quickBooksPayroll,
                        @Value("${WELCOME_PAGE_ENABLED:false}") boolean welcomePage,
                        @Value("${INVENTORY_ENABLED:false}") boolean inventory,
                        @Value("${MULTI_ROOM_BOOKING_ENABLED:false}") boolean multiRoomBooking,
                        @Value("${HOUSEKEEPING_ENABLED:false}") boolean housekeeping) {
        this(enabledSet(onlineBooking, remoteCheckIn, quickBooksPayroll, welcomePage, inventory, multiRoomBooking, housekeeping));
    }

    private FeatureFlags(Set<Feature> enabled) {
        this.enabled = enabled;
    }

    private static Set<Feature> enabledSet(boolean onlineBooking, boolean remoteCheckIn, boolean quickBooksPayroll,
                                           boolean welcomePage, boolean inventory, boolean multiRoomBooking,
                                           boolean housekeeping) {
        Set<Feature> on = EnumSet.noneOf(Feature.class);
        if (onlineBooking) on.add(Feature.ONLINE_BOOKING);
        if (remoteCheckIn) on.add(Feature.REMOTE_CHECKIN);
        if (quickBooksPayroll) on.add(Feature.QUICKBOOKS_PAYROLL);
        if (welcomePage) on.add(Feature.WELCOME_PAGE);
        if (inventory) on.add(Feature.INVENTORY);
        if (multiRoomBooking) on.add(Feature.MULTI_ROOM_BOOKING);
        if (housekeeping) on.add(Feature.HOUSEKEEPING);
        return on;
    }

    /** For tests: exactly these features on. */
    public static FeatureFlags with(Feature... features) {
        Set<Feature> on = EnumSet.noneOf(Feature.class);
        on.addAll(Set.of(features));
        return new FeatureFlags(on);
    }

    public boolean isEnabled(Feature feature) {
        return enabled.contains(feature);
    }
}
