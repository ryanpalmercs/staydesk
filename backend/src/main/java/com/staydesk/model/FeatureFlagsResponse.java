package com.staydesk.model;

public record FeatureFlagsResponse(boolean multiRoomBookingEnabled, boolean onlineBookingEnabled, boolean remoteCheckInEnabled,
                                   boolean quickBooksPayrollEnabled, boolean welcomePageEnabled, boolean inventoryEnabled,
                                   boolean housekeepingEnabled) {
}
