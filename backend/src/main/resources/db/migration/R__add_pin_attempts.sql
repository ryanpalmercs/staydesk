-- Failed PIN attempts per username, shared by employee login and manager approval (#508). After
-- too many failures in a short window the username is locked out for a while. A row is removed
-- on the next successful attempt.
CREATE TABLE IF NOT EXISTS pin_attempts
(
    username          VARCHAR PRIMARY KEY,
    failed_count      INT         NOT NULL,
    window_started_at TIMESTAMPTZ NOT NULL,
    locked_until      TIMESTAMPTZ
);
