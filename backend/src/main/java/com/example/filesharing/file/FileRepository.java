package com.example.filesharing.file;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class FileRepository {
    private final JdbcTemplate db;

    FileRepository(JdbcTemplate db) {
        this.db = db;
    }

    record FileView(UUID id, String name, java.time.Instant createdAt, UUID folderId, boolean favorited) {
    }

    record FolderView(UUID id, UUID parentId, String name) {
    }

    record VersionView(UUID id, int versionNumber, long size, String mediaType, String status,
            java.time.Instant createdAt, String processingReason, boolean retryable) {
    }

    record QuotaView(long usedBytes, long quotaBytes) {
    }

    record Reserved(UUID fileId, UUID versionId, String key, int versionNumber) {
    }

    record Download(String key, String storageVersion, String mediaType, long size, String name) {
    }

    private UUID authorize(Jwt jwt, UUID org, String permission) {
        return db.query(
                "SELECT m.user_id FROM organization_membership m JOIN app_user u ON u.id=m.user_id JOIN role_permission rp ON rp.role_code=m.role_code WHERE m.organization_id=? AND m.removed_at IS NULL AND u.issuer=? AND u.subject=? AND rp.permission_code=?",
                (rs, n) -> rs.getObject(1, UUID.class), org, jwt.getIssuer().toString(), jwt.getSubject(), permission)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void lock(UUID org) {
        if (db.query("SELECT id FROM organization WHERE id=? FOR UPDATE", (rs, n) -> rs.getObject(1, UUID.class), org)
                .isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private void requireFile(UUID org, UUID file) {
        if (db.query("SELECT id FROM stored_file WHERE organization_id=? AND id=? AND deleted_at IS NULL",
                (rs, n) -> rs.getObject(1, UUID.class), org, file).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private void audit(UUID org, UUID actor, UUID resource, String event) {
        db.update("INSERT INTO audit_event(id,organization_id,actor_user_id,event_type,resource_id) VALUES (?,?,?,?,?)",
                UUID.randomUUID(), org, actor, event, resource);
    }

    @Transactional
    Reserved reserve(Jwt jwt, UUID org, UUID file, String filename, long size) {
        return reserve(jwt, org, file, filename, size, null);
    }

    @Transactional
    Reserved reserve(Jwt jwt, UUID org, UUID file, String filename, long size, UUID folder) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        if (file == null && folder != null)
            requireFolder(org, folder);
        Long quota = db.queryForObject("SELECT storage_quota_bytes FROM organization WHERE id=?", Long.class, org);
        Long used = db.queryForObject(
                "SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=? AND purged_at IS NULL",
                Long.class, org);
        if (size > quota - used)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Storage quota exceeded");
        if (file == null) {
            file = UUID.randomUUID();
            db.update("INSERT INTO stored_file(id,organization_id,name,created_by,folder_id) VALUES (?,?,?,?,?)", file,
                    org,
                    filename, actor, folder);
        } else
            requireFile(org, file);
        Integer number = db.queryForObject(
                "SELECT COALESCE(max(version_number),0)+1 FROM file_version WHERE organization_id=? AND file_id=?",
                Integer.class, org, file);
        UUID version = UUID.randomUUID();
        String key = org + "/" + version;
        db.update(
                "INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by) VALUES (?,?,?,?,?,?,'application/octet-stream','PENDING_UPLOAD',?)",
                version, org, file, number, key, size, actor);
        audit(org, actor, version, "FILE_UPLOAD_STARTED");
        return new Reserved(file, version, key, number);
    }

    @Transactional
    void markUploaded(Reserved reservation, String version) {
        int count = db.update(
                "UPDATE file_version SET scan_status='UPLOADED', storage_version_id=?,updated_at=now() WHERE id=? AND scan_status='PENDING_UPLOAD'",
                version, reservation.versionId());
        if (count != 1)
            throw new IllegalStateException("Upload reservation no longer active");
    }

    @Transactional
    void failUpload(Reserved reservation) {
        db.update(
                "UPDATE file_version SET scan_status='FAILED',updated_at=now() WHERE id=? AND scan_status='PENDING_UPLOAD'",
                reservation.versionId());
    }

    @Transactional(readOnly = true)
    List<FileView> list(Jwt jwt, UUID org, String search, int limit, int offset, boolean filterFolder, UUID folder,
            String sort) {
        UUID actor = authorize(jwt, org, "FILE_READ");
        if (folder != null)
            requireFolder(org, folder);
        String order = switch (sort) {
            case "newest" -> "f.created_at DESC,f.id";
            case "oldest" -> "f.created_at ASC,f.id";
            case "name" -> "lower(f.name),f.id";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid sort order");
        };
        return db.query(
                "SELECT f.id,f.name,f.created_at,f.folder_id, EXISTS (SELECT 1 FROM file_favorite fav WHERE fav.organization_id=f.organization_id AND fav.file_id=f.id AND fav.user_id=?) FROM stored_file f WHERE f.organization_id=? AND f.deleted_at IS NULL AND (?='' OR position(lower(?) in lower(f.name))>0) AND (NOT ? OR f.folder_id IS NOT DISTINCT FROM ?::uuid) ORDER BY "
                        + order + " LIMIT ? OFFSET ?",
                (rs, n) -> new FileView(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(),
                        rs.getObject(4, UUID.class), rs.getBoolean(5)),
                actor, org, search, search, filterFolder, folder, limit, offset);
    }

    @Transactional(readOnly = true)
    QuotaView quota(Jwt jwt, UUID org) {
        authorize(jwt, org, "FILE_READ");
        return db.queryForObject(
                "SELECT o.storage_quota_bytes, COALESCE((SELECT sum(v.size_bytes) FROM file_version v WHERE v.organization_id=o.id AND v.purged_at IS NULL),0) FROM organization o WHERE o.id=?",
                (rs, n) -> new QuotaView(rs.getLong(2), rs.getLong(1)), org);
    }

    @Transactional(readOnly = true)
    FileView metadata(Jwt jwt, UUID org, UUID file) {
        UUID actor = authorize(jwt, org, "FILE_READ");
        return db.query(
                "SELECT f.id,f.name,f.created_at,f.folder_id,EXISTS (SELECT 1 FROM file_favorite fav WHERE fav.organization_id=f.organization_id AND fav.file_id=f.id AND fav.user_id=?) FROM stored_file f WHERE f.organization_id=? AND f.id=? AND f.deleted_at IS NULL",
                (rs, n) -> new FileView(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(),
                        rs.getObject(4, UUID.class), rs.getBoolean(5)),
                actor, org, file).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void requireFolder(UUID org, UUID folder) {
        if (db.query("SELECT id FROM file_folder WHERE organization_id=? AND id=? AND deleted_at IS NULL",
                (rs, n) -> rs.getObject(1, UUID.class), org, folder).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @Transactional(readOnly = true)
    List<FolderView> folders(Jwt jwt, UUID org) {
        authorize(jwt, org, "FILE_READ");
        return db.query(
                "SELECT id,parent_id,name FROM file_folder WHERE organization_id=? AND deleted_at IS NULL ORDER BY name,id",
                (rs, n) -> new FolderView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)),
                org);
    }

    @Transactional
    FolderView createFolder(Jwt jwt, UUID org, UUID parent, String name) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        if (parent != null)
            requireFolder(org, parent);
        String normalized = folderName(name);
        if (!db.query(
                "SELECT id FROM file_folder WHERE organization_id=? AND parent_id IS NOT DISTINCT FROM ?::uuid AND name=? AND deleted_at IS NULL",
                (rs, n) -> rs.getObject(1, UUID.class), org, parent, normalized).isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A folder with that name already exists here");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO file_folder(id,organization_id,parent_id,name,created_by) VALUES (?,?,?,?,?)", id, org,
                parent, normalized, actor);
        audit(org, actor, id, "FOLDER_CREATED");
        return new FolderView(id, parent, normalized);
    }

    private String folderName(String name) {
        String normalized = name.trim();
        if (normalized.isEmpty() || normalized.length() > 200
                || normalized.chars().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\'))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid folder name");
        return normalized;
    }

    @Transactional
    void renameFolder(Jwt jwt, UUID org, UUID folder, String name) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFolder(org, folder);
        String normalized = folderName(name);
        UUID parent = db.queryForObject(
                "SELECT parent_id FROM file_folder WHERE organization_id=? AND id=? AND deleted_at IS NULL", UUID.class,
                org, folder);
        if (!db.query(
                "SELECT id FROM file_folder WHERE organization_id=? AND parent_id IS NOT DISTINCT FROM ?::uuid AND name=? AND id<>? AND deleted_at IS NULL",
                (rs, n) -> rs.getObject(1, UUID.class), org, parent, normalized, folder).isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A folder with that name already exists here");
        db.update("UPDATE file_folder SET name=? WHERE organization_id=? AND id=? AND deleted_at IS NULL", normalized,
                org, folder);
        audit(org, actor, folder, "FOLDER_RENAMED");
    }

    @Transactional
    void move(Jwt jwt, UUID org, UUID file, UUID folder) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFile(org, file);
        if (folder != null)
            requireFolder(org, folder);
        db.update(
                "UPDATE stored_file SET folder_id=?,updated_at=now() WHERE organization_id=? AND id=? AND deleted_at IS NULL",
                folder, org, file);
        audit(org, actor, file, "FILE_MOVED");
    }

    @Transactional
    void moveFolder(Jwt jwt, UUID org, UUID folder, UUID parent) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFolder(org, folder);
        if (parent != null) {
            requireFolder(org, parent);
            boolean cycle = !db.query("""
                    WITH RECURSIVE descendants(id) AS (
                        SELECT id FROM file_folder WHERE organization_id=? AND id=? AND deleted_at IS NULL
                        UNION
                        SELECT f.id FROM file_folder f JOIN descendants d ON f.parent_id=d.id
                        WHERE f.organization_id=? AND f.deleted_at IS NULL
                    ) SELECT id FROM descendants WHERE id=?
                    """, (rs, n) -> rs.getObject(1, UUID.class), org, folder, org, parent).isEmpty();
            if (cycle)
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A folder cannot be moved into itself or its descendants");
        }
        String name = db.queryForObject("SELECT name FROM file_folder WHERE organization_id=? AND id=?", String.class,
                org, folder);
        if (!db.query(
                "SELECT id FROM file_folder WHERE organization_id=? AND parent_id IS NOT DISTINCT FROM ?::uuid AND name=? AND id<>? AND deleted_at IS NULL",
                (rs, n) -> rs.getObject(1, UUID.class), org, parent, name, folder).isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A folder with that name already exists there");
        db.update("UPDATE file_folder SET parent_id=? WHERE organization_id=? AND id=?", parent, org, folder);
        audit(org, actor, folder, "FOLDER_MOVED");
    }

    @Transactional
    void deleteFolder(Jwt jwt, UUID org, UUID folder) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFolder(org, folder);
        boolean hasChildren = !db.query(
                "SELECT id FROM file_folder WHERE organization_id=? AND parent_id=? AND deleted_at IS NULL LIMIT 1",
                (rs, n) -> rs.getObject(1, UUID.class), org, folder).isEmpty();
        boolean hasFiles = !db.query(
                "SELECT id FROM stored_file WHERE organization_id=? AND folder_id=? AND deleted_at IS NULL LIMIT 1",
                (rs, n) -> rs.getObject(1, UUID.class), org, folder).isEmpty();
        if (hasChildren || hasFiles)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Folder is not empty");
        db.update("UPDATE file_folder SET deleted_at=now() WHERE organization_id=? AND id=? AND deleted_at IS NULL",
                org, folder);
        audit(org, actor, folder, "FOLDER_DELETED");
    }

    @Transactional(readOnly = true)
    List<VersionView> versions(Jwt jwt, UUID org, UUID file) {
        authorize(jwt, org, "FILE_READ");
        requireFile(org, file);
        return db.query(
                "SELECT id,version_number,size_bytes,media_type,scan_status,created_at,processing_reason, (scan_status='FAILED' AND storage_version_id IS NOT NULL AND purged_at IS NULL) FROM file_version WHERE organization_id=? AND file_id=? ORDER BY version_number DESC",
                (rs, n) -> new VersionView(rs.getObject(1, UUID.class), rs.getInt(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5), rs.getTimestamp(6).toInstant(), rs.getString(7), rs.getBoolean(8)),
                org, file);
    }

    @Transactional
    void retryProcessing(Jwt jwt, UUID org, UUID file, UUID version) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFile(org, file);
        int changed = db.update(
                "UPDATE file_version SET scan_status='UPLOADED',scan_attempts=0,next_attempt_at=now(),processing_reason=NULL,lease_id=NULL,lease_expires_at=NULL,updated_at=now() WHERE organization_id=? AND file_id=? AND id=? AND scan_status='FAILED' AND storage_version_id IS NOT NULL AND purged_at IS NULL",
                org, file, version);
        if (changed != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Version cannot be retried");
        audit(org, actor, version, "FILE_PROCESSING_RETRIED");
    }

    @Transactional(readOnly = true)
    Download download(Jwt jwt, UUID org, UUID file, UUID version) {
        authorize(jwt, org, "FILE_READ");
        return db.query(
                "SELECT v.object_key,v.storage_version_id,v.media_type,v.size_bytes,f.name FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id WHERE v.organization_id=? AND v.file_id=? AND v.id=? AND v.scan_status='AVAILABLE' AND f.deleted_at IS NULL",
                (rs, n) -> new Download(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getString(5)),
                org, file, version).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    void delete(Jwt jwt, UUID org, UUID file) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_WRITE");
        requireFile(org, file);
        db.update("UPDATE stored_file SET deleted_at=now(),updated_at=now() WHERE organization_id=? AND id=?", org,
                file);
        audit(org, actor, file, "FILE_DELETED");
    }

    @Transactional
    void addFavorite(Jwt jwt, UUID org, UUID file) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_READ");
        requireFile(org, file);
        db.update("INSERT INTO file_favorite (organization_id, user_id, file_id) VALUES (?, ?, ?) "
                + "ON CONFLICT (organization_id, user_id, file_id) DO NOTHING", org, actor, file);
    }

    @Transactional
    boolean isFavorite(Jwt jwt, UUID org, UUID file) {
        UUID actor = authorize(jwt, org, "FILE_READ");
        requireFile(org, file);
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM file_favorite WHERE organization_id=? AND user_id=? AND file_id=?)",
                Boolean.class, org, actor, file));
    }

    @Transactional
    void removeFavorite(Jwt jwt, UUID org, UUID file) {
        lock(org);
        UUID actor = authorize(jwt, org, "FILE_READ");
        requireFile(org, file);
        db.update("DELETE FROM file_favorite WHERE organization_id=? AND user_id=? AND file_id=?",
                org, actor, file);
    }

    @Transactional(readOnly = true)
    List<FileView> listFavorites(Jwt jwt, UUID org, int limit, int offset) {
        UUID actor = authorize(jwt, org, "FILE_READ");
        return db.query(
                "SELECT f.id, f.name, f.created_at, f.folder_id FROM file_favorite fav "
                        + "JOIN stored_file f ON f.organization_id=fav.organization_id AND f.id=fav.file_id "
                        + "WHERE fav.organization_id=? AND fav.user_id=? AND f.deleted_at IS NULL "
                        + "ORDER BY fav.created_at DESC, f.id LIMIT ? OFFSET ?",
                (rs, n) -> new FileView(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getObject(4, UUID.class), true),
                org, actor, limit, offset);
    }
}
