package com.example.filesharing.file;

import com.example.filesharing.platform.storage.ObjectStorage;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * Holds the reservation lock throughout the object write and version recording.
 */
@Service
class FileUploadWriter {
    private final JdbcTemplate db;
    private final ObjectStorage storage;

    FileUploadWriter(JdbcTemplate db, ObjectStorage storage) {
        this.db = db;
        this.storage = storage;
    }

    @Transactional(rollbackFor = Exception.class)
    void write(FileRepository.Reserved reservation, MultipartFile file) throws IOException {
        var active = db.query(
                "SELECT v.id FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE v.id=? AND v.scan_status='PENDING_UPLOAD' AND v.purged_at IS NULL AND f.deleted_at IS NULL FOR UPDATE OF v",
                (rs, n) -> rs.getObject(1, UUID.class), reservation.versionId());
        if (active.isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Upload reservation is no longer active");
        try (var input = file.getInputStream()) {
            var object = storage.put(reservation.key(), input, file.getSize(), "application/octet-stream");
            db.update("UPDATE file_version SET scan_status='UPLOADED',storage_version_id=?,updated_at=now() WHERE id=?",
                    object.versionId(), reservation.versionId());
        }
    }
}
