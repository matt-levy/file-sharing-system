package com.example.filesharing.organization;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class MembershipService {
    private final JdbcTemplate db;

    MembershipService(JdbcTemplate db) {
        this.db = db;
    }

    private record Actor(UUID id, MembershipController.Role role) {
    }

    private Actor actor(Jwt jwt, UUID org) {
        return db.query(
                "SELECT u.id, m.role_code FROM organization_membership m JOIN app_user u ON u.id=m.user_id WHERE m.organization_id=? AND u.issuer=? AND u.subject=? AND m.removed_at IS NULL",
                (rs, n) -> new Actor(rs.getObject("id", UUID.class),
                        MembershipController.Role.valueOf(rs.getString("role_code"))),
                org, jwt.getIssuer().toString(), jwt.getSubject()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional(readOnly = true)
    List<MembershipController.Member> list(Jwt jwt, UUID org) {
        actor(jwt, org);
        return db.query(
                "SELECT m.user_id, m.role_code, u.display_name, u.email FROM organization_membership m JOIN app_user u ON u.id=m.user_id WHERE m.organization_id=? AND m.removed_at IS NULL ORDER BY m.created_at, m.user_id",
                (rs, n) -> new MembershipController.Member(rs.getObject("user_id", UUID.class),
                        MembershipController.Role.valueOf(rs.getString("role_code")), rs.getString("display_name"),
                        rs.getString("email")),
                org);
    }

    private MembershipController.Role lockAndAuthorize(Jwt jwt, UUID org, UUID target,
            MembershipController.Role desired) {
        // Serialize changes within an organization so concurrent requests cannot remove
        // the last owner.
        if (db.query("SELECT id FROM organization WHERE id=? FOR UPDATE", (rs, n) -> rs.getObject(1, UUID.class), org)
                .isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Actor actor = actor(jwt, org);
        MembershipController.Role current = db.query(
                "SELECT role_code FROM organization_membership WHERE organization_id=? AND user_id=? AND removed_at IS NULL",
                (rs, n) -> MembershipController.Role.valueOf(rs.getString(1)), org, target).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (actor.role() == MembershipController.Role.MEMBER ||
                (actor.role() == MembershipController.Role.ADMINISTRATOR && (current != MembershipController.Role.MEMBER
                        || (desired != null && desired != MembershipController.Role.MEMBER))))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (current == MembershipController.Role.OWNER && desired != MembershipController.Role.OWNER &&
                db.queryForObject(
                        "SELECT count(*) FROM organization_membership WHERE organization_id=? AND role_code='OWNER' AND removed_at IS NULL",
                        Long.class, org) <= 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Organization must retain an owner");
        return current;
    }

    @Transactional
    MembershipController.Member changeRole(Jwt jwt, UUID org, UUID target, MembershipController.Role role) {
        MembershipController.Role previous = lockAndAuthorize(jwt, org, target, role);
        if (previous != role) {
            db.update(
                    "UPDATE organization_membership SET role_code=?, updated_at=now() WHERE organization_id=? AND user_id=?",
                    role.name(), org, target);
            audit(jwt, org, target, "MEMBERSHIP_ROLE_CHANGED");
        }
        return db.queryForObject("SELECT u.display_name,u.email FROM app_user u WHERE u.id=?",
                (rs, n) -> new MembershipController.Member(target, role, rs.getString("display_name"),
                        rs.getString("email")),
                target);
    }

    @Transactional
    void remove(Jwt jwt, UUID org, UUID target) {
        lockAndAuthorize(jwt, org, target, null);
        audit(jwt, org, target, "MEMBERSHIP_REMOVED");
        db.update(
                "UPDATE organization_membership SET removed_at=now(), updated_at=now() WHERE organization_id=? AND user_id=?",
                org, target);
    }

    private void audit(Jwt jwt, UUID org, UUID target, String type) {
        db.update(
                "INSERT INTO audit_event(id, organization_id, actor_user_id, event_type, resource_id) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), org, actor(jwt, org).id(), type, target);
    }
}
