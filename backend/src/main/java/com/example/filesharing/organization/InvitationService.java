package com.example.filesharing.organization;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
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
class InvitationService implements InvitationDeliverySource {
    private final JdbcTemplate db;
    private final InvitationDeliveryQueue delivery;
    private final SecureRandom random = new SecureRandom();

    InvitationService(JdbcTemplate db, InvitationDeliveryQueue delivery) {
        this.db = db;
        this.delivery = delivery;
    }

    private record Actor(UUID id, MembershipController.Role role) {
    }

    private record Pending(UUID id, UUID org, String email, MembershipController.Role role) {
    }

    private Actor manager(Jwt jwt, UUID org) {
        Actor actor = db.query(
                "SELECT u.id,m.role_code FROM organization_membership m JOIN app_user u ON u.id=m.user_id WHERE m.organization_id=? AND m.removed_at IS NULL AND u.issuer=? AND u.subject=?",
                (rs, n) -> new Actor(rs.getObject(1, UUID.class), MembershipController.Role.valueOf(rs.getString(2))),
                org, jwt.getIssuer().toString(), jwt.getSubject())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (actor.role() == MembershipController.Role.MEMBER)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return actor;
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void audit(UUID org, UUID actor, UUID resource, String event) {
        db.update("INSERT INTO audit_event(id,organization_id,actor_user_id,event_type,resource_id) VALUES (?,?,?,?,?)",
                UUID.randomUUID(), org, actor, event, resource);
    }

    private void lockOrganization(UUID org) {
        if (db.query("SELECT id FROM organization WHERE id=? FOR UPDATE", (rs, n) -> rs.getObject(1, UUID.class), org)
                .isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private InvitationController.Invitation map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new InvitationController.Invitation(rs.getObject("id", UUID.class), rs.getString("email"),
                MembershipController.Role.valueOf(rs.getString("role_code")), rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant(),
                rs.getTimestamp("accepted_at") == null ? null : rs.getTimestamp("accepted_at").toInstant(),
                rs.getString("delivery_status"));
    }

    @Transactional
    InvitationController.Invitation create(Jwt jwt, UUID org, String email, MembershipController.Role role) {
        lockOrganization(org);
        Actor actor = manager(jwt, org);
        if (role == MembershipController.Role.OWNER
                || (actor.role() != MembershipController.Role.OWNER && role != MembershipController.Role.MEMBER))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        UUID id = UUID.randomUUID();
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        db.update(
                "INSERT INTO membership_invitation(id,organization_id,email,role_code,token_hash,expires_at,created_by) VALUES (?,?,?,?,?,now()+interval '7 days',?)",
                id, org, normalized, role.name(), hash(token), actor.id());
        audit(org, actor.id(), id, "MEMBERSHIP_INVITED");
        delivery.enqueue(Kind.MEMBERSHIP, id);
        return db.queryForObject(
                "SELECT i.*,COALESCE(d.status,'SENT') delivery_status FROM membership_invitation i LEFT JOIN invitation_delivery d ON d.kind='MEMBERSHIP' AND d.invitation_id=i.id WHERE i.id=?",
                this::map, id);
    }

    @Transactional(readOnly = true)
    List<InvitationController.Invitation> list(Jwt jwt, UUID org) {
        manager(jwt, org);
        return db.query(
                "SELECT i.*,COALESCE(d.status,'SENT') delivery_status FROM membership_invitation i LEFT JOIN invitation_delivery d ON d.kind='MEMBERSHIP' AND d.invitation_id=i.id WHERE i.organization_id=? ORDER BY i.created_at DESC",
                this::map, org);
    }

    @Override
    public Kind kind() {
        return Kind.MEMBERSHIP;
    }

    @Override
    @Transactional
    public Optional<Message> prepare(UUID invitationId, byte[] tokenHash, UUID deliveryId, UUID leaseId) {
        var organizations = db.query("SELECT organization_id FROM membership_invitation WHERE id=?",
                (rs, n) -> rs.getObject(1, UUID.class), invitationId);
        if (organizations.isEmpty())
            return Optional.empty();
        lockOrganization(organizations.getFirst());
        if (db.query(
                "SELECT id FROM invitation_delivery WHERE id=? AND lease_id=? AND status='SENDING' AND lease_expires_at>now() FOR UPDATE",
                (rs, n) -> rs.getObject(1, UUID.class), deliveryId, leaseId).isEmpty())
            return Optional.empty();
        var prepared = db.query(
                """
                        UPDATE membership_invitation SET token_hash=? WHERE id=? AND revoked_at IS NULL AND accepted_at IS NULL AND expires_at>now()
                        AND EXISTS (SELECT 1 FROM invitation_delivery d WHERE d.id=? AND d.lease_id=? AND d.status='SENDING' AND d.lease_expires_at>now())
                        RETURNING email
                        """,
                (rs, n) -> new Message(rs.getString(1), "Organization invitation", "invite",
                        "Sign in with the verified email address that received this message to accept your invitation: "),
                tokenHash, invitationId, deliveryId, leaseId).stream().findFirst();
        if (prepared.isEmpty()
                && !db.query("SELECT id FROM membership_invitation WHERE id=? AND accepted_at IS NOT NULL",
                        (rs, n) -> rs.getObject(1, UUID.class), invitationId).isEmpty())
            db.update(
                    "UPDATE invitation_delivery SET status='SENT',lease_id=NULL,lease_expires_at=NULL,updated_at=now() WHERE id=? AND lease_id=? AND status='SENDING'",
                    deliveryId, leaseId);
        return prepared;
    }

    @Transactional
    void retry(Jwt jwt, UUID org, UUID id) {
        lockOrganization(org);
        Actor actor = manager(jwt, org);
        if (db.query(
                "SELECT id FROM membership_invitation WHERE id=? AND organization_id=? AND revoked_at IS NULL AND accepted_at IS NULL AND expires_at>now() AND (role_code='MEMBER' OR ?='OWNER')",
                (rs, n) -> rs.getObject(1, UUID.class), id, org, actor.role().name()).isEmpty()
                || !delivery.retry(Kind.MEMBERSHIP, id))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @Transactional
    void revoke(Jwt jwt, UUID org, UUID id) {
        lockOrganization(org);
        Actor actor = manager(jwt, org);
        int updated = db.update(
                "UPDATE membership_invitation SET revoked_at=now() WHERE id=? AND organization_id=? AND revoked_at IS NULL AND accepted_at IS NULL AND (role_code='MEMBER' OR ?='OWNER')",
                id, org, actor.role().name());
        if (updated == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        audit(org, actor.id(), id, "MEMBERSHIP_INVITATION_REVOKED");
    }

    @Transactional
    void accept(Jwt jwt, String token) {
        String email = jwt.getClaimAsString("email");
        if (!Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")) || email == null || email.isBlank())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Verified email required");
        List<Pending> matches = db.query(
                "SELECT id, organization_id, email, role_code FROM membership_invitation WHERE token_hash=? AND revoked_at IS NULL AND accepted_at IS NULL AND expires_at>now()",
                (rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        MembershipController.Role.valueOf(rs.getString(4))),
                hash(token));
        if (matches.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Pending invite = matches.getFirst();
        if (!invite.email().equalsIgnoreCase(email.trim()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        lockOrganization(invite.org());
        int claimed = db.update(
                "UPDATE membership_invitation SET accepted_at=now() WHERE id=? AND revoked_at IS NULL AND accepted_at IS NULL AND expires_at>now()",
                invite.id());
        if (claimed != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String displayName = jwt.getClaimAsString("name");
        if (displayName != null && displayName.length() > 200)
            displayName = displayName.substring(0, 200);
        db.update(
                "INSERT INTO app_user(id,issuer,subject,email,display_name) VALUES (?,?,?,?,?) ON CONFLICT (issuer,subject) DO UPDATE SET email=EXCLUDED.email,display_name=EXCLUDED.display_name,updated_at=now()",
                UUID.randomUUID(), jwt.getIssuer().toString(), jwt.getSubject(), email, displayName);
        UUID user = db.queryForObject("SELECT id FROM app_user WHERE issuer=? AND subject=?", UUID.class,
                jwt.getIssuer().toString(), jwt.getSubject());
        int inserted = db.update(
                "INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,?) ON CONFLICT (organization_id,user_id) DO UPDATE SET role_code=EXCLUDED.role_code,removed_at=NULL,updated_at=now() WHERE organization_membership.removed_at IS NOT NULL",
                invite.org(), user, invite.role().name());
        if (inserted != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Already a member");
        audit(invite.org(), user, invite.id(), "MEMBERSHIP_INVITATION_ACCEPTED");
    }
}
