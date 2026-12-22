-- Days before check-in a paid reservation can be cancelled for a full refund. Inside the window the
-- guest forfeits the first night (#501). The default is 2 until the motel confirms; staff can change it.
INSERT INTO property_settings (name, value)
VALUES ('cancellation_window_days', '2')
ON CONFLICT (name) DO NOTHING;
