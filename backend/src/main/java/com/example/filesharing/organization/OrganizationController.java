package com.example.filesharing.organization;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/organizations")
class OrganizationController {
    private final OrganizationService organizations;

    OrganizationController(OrganizationService organizations) {
        this.organizations = organizations;
    }

    record CreateOrganization(@NotBlank @Size(max = 200) String name) {
    }

    record OrganizationView(UUID id, String name, String role) {
    }

    @PostMapping
    ResponseEntity<OrganizationView> create(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateOrganization request) {
        OrganizationView result = organizations.create(jwt, request.name());
        return ResponseEntity.created(URI.create("/api/organizations/" + result.id())).body(result);
    }

    @GetMapping
    List<OrganizationView> list(@AuthenticationPrincipal Jwt jwt) {
        return organizations.list(jwt);
    }

    @GetMapping("/{id}")
    OrganizationView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return organizations.get(jwt, id);
    }
}
