package com.example.filesharing.file;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class ShareRateLimiter {
    private final JdbcTemplate db;
    ShareRateLimiter(JdbcTemplate db) { this.db = db; }

    static byte[] digest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    boolean allow(String key, int limit) {
        Integer count = db.queryForObject("""
                INSERT INTO share_rate_limit(bucket_key, attempts) VALUES (?, 1)
                ON CONFLICT (bucket_key) DO UPDATE SET
                attempts = CASE WHEN share_rate_limit.window_start < now()-interval '1 hour' THEN 1 ELSE share_rate_limit.attempts+1 END,
                window_start = CASE WHEN share_rate_limit.window_start < now()-interval '1 hour' THEN now() ELSE share_rate_limit.window_start END
                RETURNING attempts
                """, Integer.class, digest(key));
        return count != null && count <= limit;
    }
}
