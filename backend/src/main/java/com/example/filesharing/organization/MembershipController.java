package com.example.filesharing.organization;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/organizations/{organizationId}/members")
class MembershipController {
    private final MembershipService memberships;

    MembershipController(MembershipService memberships) {
        this.memberships = memberships;
    }

    enum Role {
        OWNER, ADMINISTRATOR, MEMBER
    }

    record ChangeRole(@NotNull Role role) {
    }

    record Member(UUID userId, Role role, String displayName, String email) {
    }

    @GetMapping
    List<Member> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return memberships.list(jwt, organizationId);
    }

    @PutMapping("/{userId}/role")
    Member changeRole(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
            @PathVariable UUID userId, @Valid @RequestBody ChangeRole change) {
        return memberships.changeRole(jwt, organizationId, userId, change.role());
    }

    @DeleteMapping("/{userId}")
    ResponseEntity<Void> remove(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
            @PathVariable UUID userId) {
        memberships.remove(jwt, organizationId, userId);
        return ResponseEntity.noContent().build();
    }
}
