package com.example.filesharing.file;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/organizations/{org}/folders")
@ConditionalOnProperty(name="app.files.api-enabled", havingValue="true")
class FolderController {
    private final FileRepository files;
    FolderController(FileRepository files) { this.files = files; }
    record Create(@NotBlank @Size(max=200) String name, UUID parentId) { }
    record Move(UUID parentId) { }
    record Rename(@NotBlank @Size(max=200) String name) { }
    @GetMapping
    List<FileRepository.FolderView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) {
        return files.folders(jwt, org);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    FileRepository.FolderView create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @Valid @RequestBody Create request) {
        return files.createFolder(jwt, org, request.parentId(), request.name());
    }
    @PutMapping("/{folder}/parent")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void move(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID folder, @RequestBody Move request) {
        files.moveFolder(jwt, org, folder, request.parentId());
    }
    @PutMapping("/{folder}/name")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void rename(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID folder, @Valid @RequestBody Rename request) {
        files.renameFolder(jwt, org, folder, request.name());
    }
    @DeleteMapping("/{folder}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID folder) {
        files.deleteFolder(jwt, org, folder);
    }
}
