package com.staydesk.feature;

/** A feature that ships turned off and is switched on with its env var once the motel is ready for it. */
public enum Feature {
    /** Guests book online at /book. Fill the cancellation policy on the Terms page before turning this on. */
    ONLINE_BOOKING,
    /** Guests check themselves in from a texted/emailed link. Needs a lock on every room. */
    REMOTE_CHECKIN,
    /** QuickBooks connection, employee sync and hours sync. */
    QUICKBOOKS_PAYROLL,
    /** The redesigned public Welcome page. While off, the current page is shown. */
    WELCOME_PAGE,
    /** Inventory tracking (supplies, restocks, low-stock alerts). */
    INVENTORY,
    /** Booking several rooms in one reservation. */
    MULTI_ROOM_BOOKING,
    /**
     * The housekeeping board (room cleaning status and assignments). While off, checkout still
     * records rooms as dirty, so the board is current when it's turned on.
     */
    HOUSEKEEPING
}
