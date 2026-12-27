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
class OrganizationService {
    private final JdbcTemplate db;

    OrganizationService(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    OrganizationController.OrganizationView create(Jwt jwt, String name) {
        String issuer = jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        String email = Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")) ? jwt.getClaimAsString("email")
                : null;
        String displayName = jwt.getClaimAsString("name");
        if (displayName != null && displayName.length() > 200)
            displayName = displayName.substring(0, 200);
        db.update(
                "INSERT INTO app_user (id, issuer, subject, email, display_name) VALUES (?, ?, ?, ?, ?) ON CONFLICT (issuer, subject) DO UPDATE SET email=EXCLUDED.email, display_name=EXCLUDED.display_name, updated_at=now()",
                UUID.randomUUID(), issuer, subject, email, displayName);
        UUID userId = db.queryForObject("SELECT id FROM app_user WHERE issuer = ? AND subject = ?", UUID.class, issuer,
                subject);
        UUID id = UUID.randomUUID();
        String normalizedName = name.trim();
        db.update("INSERT INTO organization (id, name) VALUES (?, ?)", id, normalizedName);
        db.update("INSERT INTO organization_membership (organization_id, user_id, role_code) VALUES (?, ?, 'OWNER')",
                id, userId);
        db.update(
                "INSERT INTO audit_event (id, organization_id, actor_user_id, event_type, resource_id) VALUES (?, ?, ?, 'ORGANIZATION_CREATED', ?)",
                UUID.randomUUID(), id, userId, id);
        return new OrganizationController.OrganizationView(id, normalizedName, "OWNER");
    }

    @Transactional(readOnly = true)
    List<OrganizationController.OrganizationView> list(Jwt jwt) {
        return db.query(
                "SELECT o.id, o.name, m.role_code FROM organization o JOIN organization_membership m ON m.organization_id = o.id JOIN app_user u ON u.id = m.user_id WHERE u.issuer = ? AND u.subject = ? AND m.removed_at IS NULL ORDER BY o.created_at, o.id",
                (rs, row) -> new OrganizationController.OrganizationView(rs.getObject("id", UUID.class),
                        rs.getString("name"), rs.getString("role_code")),
                jwt.getIssuer().toString(), jwt.getSubject());
    }

    @Transactional(readOnly = true)
    OrganizationController.OrganizationView get(Jwt jwt, UUID id) {
        return db.query(
                "SELECT o.id, o.name, m.role_code FROM organization o JOIN organization_membership m ON m.organization_id = o.id JOIN app_user u ON u.id = m.user_id WHERE o.id = ? AND u.issuer = ? AND u.subject = ? AND m.removed_at IS NULL",
                (rs, row) -> new OrganizationController.OrganizationView(rs.getObject("id", UUID.class),
                        rs.getString("name"), rs.getString("role_code")),
                id, jwt.getIssuer().toString(), jwt.getSubject())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
