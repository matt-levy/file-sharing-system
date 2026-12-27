package com.example.filesharing.organization;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class InvitationController {
    private final InvitationService invitations;

    InvitationController(InvitationService invitations) {
        this.invitations = invitations;
    }

    record Create(@NotBlank @Email @Size(max = 254) @Pattern(regexp = "^[^\\r\\n]+$") String email,
            @NotNull MembershipController.Role role) {
    }

    record Accept(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{43}$") String token) {
    }

    record Invitation(UUID id, String email, MembershipController.Role role, Instant expiresAt, Instant revokedAt,
            Instant acceptedAt, String deliveryStatus) {
    }

    @PostMapping("/organizations/{org}/invitations/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retry(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID id) { invitations.retry(jwt, org, id); }

    @PostMapping("/organizations/{org}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    Invitation create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @Valid @RequestBody Create request) {
        return invitations.create(jwt, org, request.email(), request.role());
    }

    @GetMapping("/organizations/{org}/invitations")
    List<Invitation> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) {
        return invitations.list(jwt, org);
    }

    @DeleteMapping("/organizations/{org}/invitations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID id) {
        invitations.revoke(jwt, org, id);
    }

    @PostMapping("/invitations/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Accept request) {
        invitations.accept(jwt, request.token());
    }
}
