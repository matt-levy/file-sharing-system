package com.example.filesharing.file;

import com.example.filesharing.platform.storage.ObjectStorage;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes only explicitly deleted files and only the recorded immutable object
 * version.
 */
@Component
@ConditionalOnProperty(name = "app.files.cleanup-enabled", havingValue = "true")
class DeletedVersionCleaner {
    private final JdbcTemplate db;
    private final ObjectStorage storage;

    DeletedVersionCleaner(JdbcTemplate db, ObjectStorage storage) {
        this.db = db;
        this.storage = storage;
    }

    record Candidate(UUID id, String key, String version) {
    }

    @Scheduled(fixedDelayString = "${app.files.cleanup-interval-ms:30000}", initialDelayString = "${app.files.cleanup-initial-delay-ms:30000}")
    @Transactional
    void cleanOne() {
        db.update(
                """
                        UPDATE file_version SET scan_status='FAILED',lease_id=NULL,lease_expires_at=NULL,updated_at=now()
                        WHERE id IN (SELECT v.id FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id
                          WHERE f.deleted_at IS NOT NULL AND v.scan_status='SCANNING' AND v.lease_expires_at<now()
                          FOR UPDATE OF v SKIP LOCKED)
                        """);
        var candidates = db.query(
                "SELECT v.id,v.object_key,v.storage_version_id FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE f.deleted_at IS NOT NULL AND v.purged_at IS NULL AND v.storage_version_id IS NOT NULL AND v.scan_status<>'SCANNING' ORDER BY f.deleted_at,v.id FOR UPDATE OF v SKIP LOCKED LIMIT 1",
                (rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)));
        if (candidates.isEmpty())
            return;
        Candidate candidate = candidates.getFirst();
        try {
            storage.delete(new ObjectStorage.StoredObject(candidate.key(), candidate.version()));
            db.update(
                    "UPDATE file_version v SET purged_at=now(),updated_at=now() WHERE v.id=? AND v.purged_at IS NULL AND EXISTS (SELECT 1 FROM stored_file f WHERE f.id=v.file_id AND f.organization_id=v.organization_id AND f.deleted_at IS NOT NULL)",
                    candidate.id());
        } catch (RuntimeException ignored) {
            // Leave the row unpurged and the quota reserved for the next retry.
        }
    }
}
