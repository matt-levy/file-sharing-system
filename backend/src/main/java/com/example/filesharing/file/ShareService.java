package com.example.filesharing.file;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Optional;
import com.example.filesharing.platform.mail.InvitationDeliveryQueue;
import com.example.filesharing.platform.mail.InvitationDeliverySource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class ShareService implements InvitationDeliverySource {
    private final JdbcTemplate db;
    private final ShareRateLimiter limits;
    private final InvitationDeliveryQueue delivery;
    private final SecureRandom random = new SecureRandom();

    ShareService(JdbcTemplate db, ShareRateLimiter limits, InvitationDeliveryQueue delivery) {
        this.db = db; this.limits = limits; this.delivery = delivery;
    }

    record Share(UUID id, UUID fileId, UUID versionId, String filename, String email, Instant expiresAt,
            Instant revokedAt, Instant createdAt, long downloads, String deliveryStatus) { }
    record Access(String key, String storageVersion, String mediaType, long size, String name) { }

    private UUID authorize(Jwt jwt, UUID org) {
        return db.query("""
                SELECT u.id FROM organization_membership m JOIN app_user u ON u.id=m.user_id
                JOIN role_permission rp ON rp.role_code=m.role_code
                WHERE m.organization_id=? AND m.removed_at IS NULL AND u.issuer=? AND u.subject=? AND rp.permission_code='FILE_SHARE'
                """, (rs,n) -> rs.getObject(1, UUID.class), org, jwt.getIssuer().toString(), jwt.getSubject())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void limit(Jwt jwt, String action, int max) {
        if (!limits.allow(action + "\n" + jwt.getIssuer() + "\n" + jwt.getSubject(), max))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    }

    private void audit(UUID org, UUID actor, UUID share, String event) {
        db.update("INSERT INTO audit_event(id,organization_id,actor_user_id,event_type,resource_id) VALUES (?,?,?,?,?)",
                UUID.randomUUID(), org, actor, event, share);
    }

    @Transactional
    void create(Jwt jwt, UUID org, UUID file, UUID version, String email, Instant expiry) {
        limit(jwt, "share-create", 30);
        UUID actor = authorize(jwt, org);
        Instant now = Instant.now();
        if (expiry == null || !expiry.isAfter(now.plus(1, ChronoUnit.MINUTES)) || expiry.isAfter(now.plus(30, ChronoUnit.DAYS)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expiration must be between one minute and 30 days");
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (db.query("""
                SELECT v.id FROM file_version v JOIN stored_file f ON f.id=v.file_id AND f.organization_id=v.organization_id
                WHERE v.organization_id=? AND v.file_id=? AND v.id=? AND v.scan_status='AVAILABLE' AND f.deleted_at IS NULL
                FOR SHARE OF v,f
                """, (rs,n) -> rs.getObject(1, UUID.class), org, file, version).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!db.query("""
                SELECT 1 FROM organization_membership m JOIN app_user u ON u.id=m.user_id
                WHERE m.organization_id=? AND m.removed_at IS NULL AND lower(u.email)=?
                """, (rs,n) -> 1, org, normalized).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recipient is an organization member");
        db.update("INSERT INTO external_recipient(id,organization_id,email) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                UUID.randomUUID(), org, normalized);
        UUID recipient = db.queryForObject("SELECT id FROM external_recipient WHERE organization_id=? AND lower(email)=?", UUID.class, org, normalized);
        byte[] raw = new byte[32]; random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO file_sharing_invitation(id,organization_id,file_id,file_version_id,recipient_id,token_hash,expires_at,created_by)
                VALUES (?,?,?,?,?,?,?,?)
                """, id, org, file, version, recipient, ShareRateLimiter.digest(token), java.sql.Timestamp.from(expiry), actor);
        audit(org, actor, id, "FILE_SHARE_CREATED");
        delivery.enqueue(Kind.SHARE,id);
    }

    @Transactional(readOnly = true)
    List<Share> list(Jwt jwt, UUID org) {
        authorize(jwt, org);
        return db.query("""
                SELECT s.id,s.file_id,s.file_version_id,f.name,r.email,s.expires_at,s.revoked_at,s.created_at,
                       (SELECT count(*) FROM share_download_event e WHERE e.share_id=s.id) downloads,
                       COALESCE((SELECT d.status FROM invitation_delivery d WHERE d.kind='SHARE' AND d.invitation_id=s.id),'SENT') delivery_status
                FROM file_sharing_invitation s JOIN stored_file f ON f.id=s.file_id AND f.organization_id=s.organization_id
                JOIN external_recipient r ON r.id=s.recipient_id AND r.organization_id=s.organization_id
                WHERE s.organization_id=? ORDER BY s.created_at DESC
                """, (rs,n) -> new Share(rs.getObject(1,UUID.class), rs.getObject(2,UUID.class), rs.getObject(3,UUID.class),
                        rs.getString(4),rs.getString(5),rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7)==null ? null : rs.getTimestamp(7).toInstant(),rs.getTimestamp(8).toInstant(),rs.getLong(9),rs.getString(10)), org);
    }

    @Override public Kind kind() { return Kind.SHARE; }

    @Override
    @Transactional
    public Optional<Message> prepare(UUID invitationId, byte[] tokenHash, UUID deliveryId, UUID leaseId) {
        if (db.query("SELECT id FROM invitation_delivery WHERE id=? AND lease_id=? AND status='SENDING' AND lease_expires_at>now() FOR UPDATE",
                (rs,n) -> rs.getObject(1,UUID.class), deliveryId, leaseId).isEmpty()) return Optional.empty();
        var prepared=db.query("""
                UPDATE file_sharing_invitation s SET token_hash=? FROM external_recipient r,stored_file f,file_version v
                WHERE s.id=? AND r.id=s.recipient_id AND r.organization_id=s.organization_id
                  AND f.id=s.file_id AND f.organization_id=s.organization_id AND f.deleted_at IS NULL
                  AND v.id=s.file_version_id AND v.file_id=s.file_id AND v.organization_id=s.organization_id AND v.scan_status='AVAILABLE'
                  AND s.revoked_at IS NULL AND s.verified_at IS NULL AND s.expires_at>now()
                  AND EXISTS (SELECT 1 FROM invitation_delivery d WHERE d.id=? AND d.lease_id=? AND d.status='SENDING' AND d.lease_expires_at>now())
                RETURNING r.email
                """, (rs,n) -> new Message(rs.getString(1),"A document has been shared with you","share",
                        "Sign in with this verified email address to access the document: "),
                tokenHash,invitationId,deliveryId,leaseId).stream().findFirst();
        if (prepared.isEmpty() && !db.query("SELECT id FROM file_sharing_invitation WHERE id=? AND verified_at IS NOT NULL",
                (rs,n) -> rs.getObject(1,UUID.class),invitationId).isEmpty())
            db.update("UPDATE invitation_delivery SET status='SENT',lease_id=NULL,lease_expires_at=NULL,updated_at=now() WHERE id=? AND lease_id=? AND status='SENDING'",deliveryId,leaseId);
        return prepared;
    }

    @Transactional
    void retry(Jwt jwt, UUID org, UUID share) {
        authorize(jwt, org);
        if (db.query("SELECT id FROM file_sharing_invitation WHERE id=? AND organization_id=? AND revoked_at IS NULL AND expires_at>now()",
                (rs,n) -> rs.getObject(1,UUID.class),share,org).isEmpty() || !delivery.retry(Kind.SHARE,share))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @Transactional
    void revoke(Jwt jwt, UUID org, UUID share) {
        UUID actor = authorize(jwt, org);
        if (db.update("UPDATE file_sharing_invitation SET revoked_at=now() WHERE id=? AND organization_id=? AND revoked_at IS NULL", share, org) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        audit(org, actor, share, "FILE_SHARE_REVOKED");
    }

    @Transactional(readOnly = true)
    List<Instant> history(Jwt jwt, UUID org, UUID share) {
        authorize(jwt, org);
        if (db.query("SELECT id FROM file_sharing_invitation WHERE organization_id=? AND id=?",
                (rs,n) -> rs.getObject(1, UUID.class), org, share).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return db.query("SELECT occurred_at FROM share_download_event WHERE share_id=? ORDER BY occurred_at DESC LIMIT 100",
                (rs,n) -> rs.getTimestamp(1).toInstant(), share);
    }

    @Transactional
    Access access(Jwt jwt, String token) {
        limit(jwt, "share-verify", 20);
        String email = jwt.getClaimAsString("email");
        if (!Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")) || email == null || email.isBlank())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var rows = db.query("""
                SELECT s.id,s.organization_id,v.object_key,v.storage_version_id,v.media_type,v.size_bytes,f.name
                FROM file_sharing_invitation s JOIN external_recipient r ON r.id=s.recipient_id AND r.organization_id=s.organization_id
                JOIN file_version v ON v.id=s.file_version_id AND v.file_id=s.file_id AND v.organization_id=s.organization_id
                JOIN stored_file f ON f.id=s.file_id AND f.organization_id=s.organization_id
                WHERE s.token_hash=? AND lower(r.email)=? AND s.revoked_at IS NULL AND s.expires_at>now()
                  AND v.scan_status='AVAILABLE' AND f.deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM organization_membership m JOIN app_user u ON u.id=m.user_id
                    WHERE m.organization_id=s.organization_id AND m.removed_at IS NULL AND u.issuer=? AND u.subject=?)
                FOR UPDATE OF s FOR SHARE OF v,f
                """, (rs,n) -> new Object[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),
                        new Access(rs.getString(3),rs.getString(4),rs.getString(5),rs.getLong(6),rs.getString(7))},
                ShareRateLimiter.digest(token),email.trim().toLowerCase(Locale.ROOT),jwt.getIssuer().toString(),jwt.getSubject());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Object[] row = rows.getFirst(); UUID share = (UUID) row[0], org = (UUID) row[1];
        db.update("UPDATE file_sharing_invitation SET verified_at=COALESCE(verified_at,now()) WHERE id=?", share);
        db.update("INSERT INTO share_download_event(id,share_id) VALUES (?,?)", UUID.randomUUID(), share);
        audit(org, null, share, "FILE_SHARE_DOWNLOAD_AUTHORIZED");
        return (Access) row[2];
    }
}
