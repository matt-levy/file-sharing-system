package com.example.filesharing.file;

import com.example.filesharing.platform.storage.OrphanObjectStorage;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "app.files.cleanup-enabled", havingValue = "true")
class OrphanReconciler {
    private final JdbcTemplate db;
    private final OrphanObjectStorage storage;

    OrphanReconciler(JdbcTemplate db, OrphanObjectStorage storage) {
        this.db = db;
        this.storage = storage;
    }

    record Candidate(UUID id, String key) {
    }

    @Scheduled(fixedDelayString = "${app.files.cleanup-interval-ms:30000}", initialDelayString = "${app.files.cleanup-initial-delay-ms:30000}")
    @Transactional
    void reconcileOne() {
        var rows = db.query("""
                SELECT v.id,v.object_key FROM file_version v
                WHERE v.storage_version_id IS NULL AND v.scan_status IN ('PENDING_UPLOAD','FAILED')
                  AND v.updated_at < now()-interval '1 hour'
                  AND (v.orphan_checked_at IS NULL OR v.orphan_checked_at<now()-interval '1 day')
                ORDER BY v.updated_at FOR UPDATE OF v SKIP LOCKED LIMIT 1
                """, (rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getString(2)));
        if (rows.isEmpty())
            return;
        Candidate candidate = rows.getFirst();
        try {
            storage.deleteAllVersionsOfExactKey(candidate.key());
            db.update(
                    "UPDATE file_version SET scan_status='FAILED',purged_at=COALESCE(purged_at,now()),orphan_checked_at=now() WHERE id=? AND storage_version_id IS NULL AND scan_status IN ('PENDING_UPLOAD','FAILED')",
                    candidate.id());
        } catch (RuntimeException ignored) {
            // Retain quota and retry when object storage is available.
        }
    }
}
