package com.example.filesharing.file;

import com.example.filesharing.platform.storage.ObjectStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name="app.shares.enabled", havingValue="true")
class ShareController {
    private final ShareService shares;
    private final ObjectStorage storage;
    ShareController(ShareService shares, ObjectStorage storage) { this.shares = shares; this.storage = storage; }

    record Create(@NotNull UUID fileId, @NotNull UUID versionId, @NotBlank @Email @Size(max=254) String email,
            @NotNull Instant expiresAt) { }
    record Token(@NotBlank @Size(min=43,max=43) String token) { }

    @PostMapping("/organizations/{org}/shares")
    @ResponseStatus(HttpStatus.CREATED)
    void create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @Valid @RequestBody Create request) {
        shares.create(jwt, org, request.fileId(), request.versionId(), request.email(), request.expiresAt());
    }

    @GetMapping("/organizations/{org}/shares")
    List<ShareService.Share> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) { return shares.list(jwt, org); }

    @DeleteMapping("/organizations/{org}/shares/{share}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID share) { shares.revoke(jwt, org, share); }

    @PostMapping("/organizations/{org}/shares/{share}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retry(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID share) { shares.retry(jwt,org,share); }

    @GetMapping("/organizations/{org}/shares/{share}/activity")
    List<Instant> activity(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID share) {
        return shares.history(jwt, org, share);
    }

    @PostMapping("/shared-files/download")
    ResponseEntity<InputStreamResource> download(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Token token) {
        ShareService.Access value = shares.access(jwt, token.token());
        var body = new InputStreamResource(storage.read(new ObjectStorage.StoredObject(value.key(), value.storageVersion())));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(value.mediaType())).contentLength(value.size())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(value.name(), java.nio.charset.StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").cacheControl(CacheControl.noStore()).body(body);
    }
}
