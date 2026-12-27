package com.example.filesharing.file;

import com.example.filesharing.platform.scanning.MalwareScanner;
import com.example.filesharing.platform.storage.ObjectStorage;
import java.io.InputStream;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Claims work with a lease and publishes results only if it still owns that
 * lease.
 */
@Component
@ConditionalOnProperty(name = "app.files.worker-enabled", havingValue = "true")
class FileProcessingWorker {
    private static final Logger log = LoggerFactory.getLogger(FileProcessingWorker.class);
    private final AtomicLong lastReadinessWarning = new AtomicLong();
    private final JdbcTemplate db;
    private final ObjectStorage storage;
    private final MalwareScanner scanner;
    private final FileContentValidator validator;
    private final TransactionTemplate transactions;

    FileProcessingWorker(JdbcTemplate db, ObjectStorage storage, MalwareScanner scanner, FileContentValidator validator,
            org.springframework.transaction.PlatformTransactionManager manager) {
        this.db = db;
        this.storage = storage;
        this.scanner = scanner;
        this.validator = validator;
        this.transactions = new TransactionTemplate(manager);
    }

    record Work(UUID id, UUID lease, String key, String version, long size) {
    }

    @Scheduled(fixedDelayString = "${app.files.scan-interval-ms:5000}", initialDelayString = "${app.files.scan-initial-delay-ms:5000}")
    void processNext() {
        db.update(
                "UPDATE file_version SET scan_status='FAILED', updated_at=now() WHERE scan_status='PENDING_UPLOAD' AND created_at<now()-interval '1 hour'");
        db.update(
                "UPDATE file_version SET scan_status='FAILED', lease_id=NULL, lease_expires_at=NULL, updated_at=now() WHERE scan_status='SCANNING' AND lease_expires_at<now() AND scan_attempts>=3");
        try { scanner.assertReady(); }
        catch (Exception unavailable) {
            long now = System.currentTimeMillis(), last = lastReadinessWarning.get();
            if (now - last >= 60000 && lastReadinessWarning.compareAndSet(last, now))
                log.warn("File processing paused: malware scanner is unavailable or its signatures are not ready");
            return;
        }
        UUID lease = UUID.randomUUID();
        var work = db.query(
                """
                        UPDATE file_version SET scan_status='SCANNING', lease_id=?, lease_expires_at=now()+interval '5 minutes',
                            scan_attempts=scan_attempts+1, updated_at=now()
                        WHERE id=(SELECT fv.id FROM file_version fv JOIN stored_file f ON f.id=fv.file_id AND f.organization_id=fv.organization_id
                            WHERE f.deleted_at IS NULL AND fv.scan_attempts<3 AND
                            ((fv.scan_status='UPLOADED' AND fv.next_attempt_at<=now()) OR (fv.scan_status='SCANNING' AND fv.lease_expires_at<now()))
                            ORDER BY fv.created_at FOR UPDATE OF fv SKIP LOCKED LIMIT 1)
                        RETURNING id, object_key, storage_version_id, size_bytes
                        """,
                (rs, n) -> new Work(rs.getObject("id", UUID.class), lease, rs.getString("object_key"),
                        rs.getString("storage_version_id"), rs.getLong("size_bytes")),
                lease);
        if (work.isEmpty())
            return;
        Work item = work.getFirst();
        transactions.executeWithoutResult(transaction -> {
            var held = db.query(
                    "SELECT id FROM file_version WHERE id=? AND scan_status='SCANNING' AND lease_id=? FOR UPDATE SKIP LOCKED",
                    (rs, n) -> rs.getObject(1, UUID.class), item.id(), item.lease());
            if (held.isEmpty())
                return;
            scan(item);
        });
    }

    private void scan(Work item) {
        ObjectStorage.StoredObject object = new ObjectStorage.StoredObject(item.key(), item.version());
        try {
            String type;
            try (InputStream stream = storage.read(object)) {
                type = validator.validate(stream, item.size());
            }
            if (type == null) {
                finish(item, "REJECTED", null, "UNSUPPORTED_CONTENT");
                return;
            }
            MalwareScanner.Result result;
            scanner.assertReady();
            try (InputStream stream = storage.read(object)) {
                result = scanner.scan(stream, item.size());
            }
            scanner.assertReady();
            finish(item, result == MalwareScanner.Result.CLEAN ? "AVAILABLE" : "REJECTED", type,
                    result == MalwareScanner.Result.CLEAN ? null : "MALWARE_DETECTED");
        } catch (Exception error) {
            log.warn("File processing failed; a retry will be scheduled if attempts remain");
            db.update(
                    "UPDATE file_version SET scan_status=CASE WHEN scan_attempts>=3 THEN 'FAILED' ELSE 'UPLOADED' END, processing_reason='PROCESSING_ERROR', lease_id=NULL, lease_expires_at=NULL, next_attempt_at=now()+interval '30 seconds', updated_at=now() WHERE id=? AND lease_id=? AND scan_status='SCANNING'",
                    item.id(), item.lease());
        }
    }

    private void finish(Work item, String status, String type, String reason) {
        db.update(
                "UPDATE file_version v SET scan_status=?, media_type=COALESCE(?,media_type), processing_reason=?, lease_id=NULL, lease_expires_at=NULL, updated_at=now() WHERE v.id=? AND v.lease_id=? AND v.lease_expires_at>now() AND v.scan_status='SCANNING' AND EXISTS (SELECT 1 FROM stored_file f WHERE f.id=v.file_id AND f.organization_id=v.organization_id AND f.deleted_at IS NULL)",
                status, type, reason, item.id(), item.lease());
    }

}
