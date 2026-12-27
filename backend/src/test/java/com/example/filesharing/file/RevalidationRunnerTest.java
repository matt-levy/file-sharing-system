package com.example.filesharing.file;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.filesharing.platform.storage.ObjectStorage;
import com.example.filesharing.platform.scanning.MalwareScanner;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Explicit, operator-invoked local revalidation. The file API stays disabled.
 */
@SpringBootTest(properties = { "app.files.worker-enabled=true", "app.files.scan-initial-delay-ms=3600000",
        "management.health.mail.enabled=false" })
@EnabledIfEnvironmentVariable(named = "RUN_FILE_REVALIDATION", matches = "true")
class RevalidationRunnerTest {
    @Autowired
    FileProcessingWorker worker;
    @Autowired
    JdbcTemplate db;
    @Autowired
    ObjectStorage storage;
    @Autowired
    FileContentValidator validator;
    @Autowired
    MalwareScanner scanner;

    @Test
    void revalidateQueuedActiveVersions() {
        Integer count = db.queryForObject(
                "SELECT count(*) FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE v.scan_status='UPLOADED' AND f.deleted_at IS NULL",
                Integer.class);
        for (int i = 0; i < count; i++)
            worker.processNext();
        Integer remaining = db.queryForObject(
                "SELECT count(*) FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE v.scan_status='UPLOADED' AND f.deleted_at IS NULL",
                Integer.class);
        assertThat(remaining).isZero();
    }

    @Test
    void revalidateDeletedVersionsWithoutRestoringFiles() throws Exception {
        record Deleted(UUID id, String key, String objectVersion, long size) {
        }
        var versions = db.query(
                "SELECT v.id,v.object_key,v.storage_version_id,v.size_bytes FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE v.scan_status='UPLOADED' AND f.deleted_at IS NOT NULL AND v.storage_version_id IS NOT NULL",
                (rs, n) -> new Deleted(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4)));
        for (Deleted version : versions) {
            var object = new ObjectStorage.StoredObject(version.key(), version.objectVersion());
            String type;
            try (var input = storage.read(object)) {
                type = validator.validate(input, version.size());
            }
            if (type == null) {
                db.update(
                        "UPDATE file_version v SET scan_status='REJECTED',updated_at=now() WHERE v.id=? AND v.scan_status='UPLOADED' AND EXISTS (SELECT 1 FROM stored_file f WHERE f.id=v.file_id AND f.organization_id=v.organization_id AND f.deleted_at IS NOT NULL)",
                        version.id());
            } else {
                try (var input = storage.read(object)) {
                    scanner.scan(input, version.size());
                }
                // Keep structurally valid deleted versions quarantined; do not restore or purge
                // them here.
            }
        }
    }
}
