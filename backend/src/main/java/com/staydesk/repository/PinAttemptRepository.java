package com.staydesk.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

/** Failed PIN attempts per username (see PinAttemptGuard). Each change is a single statement. */
@Repository
public class PinAttemptRepository {

    private final JdbcTemplate jdbcTemplate;

    public PinAttemptRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Whether {@code username} is locked out at {@code now}. */
    public boolean isLocked(String username, Instant now) {
        Boolean locked = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM pin_attempts WHERE username = ? AND locked_until > ?)",
                Boolean.class, username, Timestamp.from(now));
        return Boolean.TRUE.equals(locked);
    }

    /**
     * Counts a failure, starting a new window if the current one began before {@code windowCutoff}.
     * Returns the count in the current window.
     */
    public int recordFailure(String username, Instant now, Instant windowCutoff) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO pin_attempts (username, failed_count, window_started_at)
                VALUES (?, 1, ?)
                ON CONFLICT (username) DO UPDATE SET
                    failed_count = CASE WHEN pin_attempts.window_started_at < ? THEN 1 ELSE pin_attempts.failed_count + 1 END,
                    window_started_at = CASE WHEN pin_attempts.window_started_at < ? THEN EXCLUDED.window_started_at
                                             ELSE pin_attempts.window_started_at END
                RETURNING failed_count
                """, Integer.class, username, Timestamp.from(now), Timestamp.from(windowCutoff), Timestamp.from(windowCutoff));
    }

    public void lockUntil(String username, Instant until) {
        jdbcTemplate.update("UPDATE pin_attempts SET locked_until = ? WHERE username = ?", Timestamp.from(until), username);
    }

    public void clear(String username) {
        jdbcTemplate.update("DELETE FROM pin_attempts WHERE username = ?", username);
    }
}
