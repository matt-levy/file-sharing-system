package com.example.filesharing.file;

import com.example.filesharing.platform.storage.ObjectStorage;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@RestController
@RequestMapping("/api/organizations/{org}/files")
@Validated
@ConditionalOnProperty(name = "app.files.api-enabled", havingValue = "true")
class FileController {
    private static final long MAX_SIZE = 20L * 1024 * 1024;
    private final FileRepository files;
    private final ObjectStorage storage;
    private final FileUploadWriter writer;

    FileController(FileRepository files, ObjectStorage storage, FileUploadWriter writer) {
        this.files = files;
        this.storage = storage;
        this.writer = writer;
    }

    record Upload(UUID fileId, UUID versionId, int versionNumber, String status) {
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    Upload upload(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) UUID folderId)
            throws IOException {
        return uploadFile(jwt, org, null, file, folderId);
    }

    @PostMapping(value = "/{fileId}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    Upload uploadVersion(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable(required = false) UUID fileId, @RequestPart("file") MultipartFile file) throws IOException {
        return uploadFile(jwt, org, fileId, file, null);
    }

    private Upload uploadFile(Jwt jwt, UUID org, UUID fileId, MultipartFile file, UUID folderId) throws IOException {
        long size = file.getSize();
        if (size <= 0 || size > MAX_SIZE)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "File size is outside the permitted range");
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank() || name.length() > 255
                || name.chars().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\'))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid file name");
        FileRepository.Reserved reserved = files.reserve(jwt, org, fileId, name, size, folderId);
        try {
            writer.write(reserved, file);
            return new Upload(reserved.fileId(), reserved.versionId(), reserved.versionNumber(), "UPLOADED");
        } catch (Exception error) {
            files.failUpload(reserved);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Upload failed", error);
        }
    }

    @GetMapping
    List<FileRepository.FileView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @RequestParam(defaultValue = "") @Size(max = 100) String search,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(required = false) String folder, @RequestParam(defaultValue = "newest") String sort) {
        UUID folderId = null;
        if (folder != null && !folder.equals("root")) {
            try {
                folderId = UUID.fromString(folder);
            } catch (IllegalArgumentException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        return files.list(jwt, org, search, limit, offset, folder != null, folderId, sort);
    }

    @GetMapping("/quota")
    FileRepository.QuotaView quota(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) {
        return files.quota(jwt, org);
    }

    record MoveFile(UUID folderId) {
    }

    @PutMapping("/{fileId}/folder")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void move(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID fileId,
            @RequestBody MoveFile request) {
        files.move(jwt, org, fileId, request.folderId());
    }

    @GetMapping("/{fileId}")
    FileRepository.FileView metadata(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId) {
        return files.metadata(jwt, org, fileId);
    }

    @GetMapping("/{fileId}/versions")
    List<FileRepository.VersionView> versions(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId) {
        return files.versions(jwt, org, fileId);
    }

    @PostMapping("/{fileId}/versions/{versionId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void retryProcessing(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId, @PathVariable UUID versionId) {
        files.retryProcessing(jwt, org, fileId, versionId);
    }

    @GetMapping("/{fileId}/versions/{versionId}/download")
    ResponseEntity<InputStreamResource> download(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId, @PathVariable UUID versionId) {
        FileRepository.Download value = files.download(jwt, org, fileId, versionId);
        var body = new InputStreamResource(
                storage.read(new ObjectStorage.StoredObject(value.key(), value.storageVersion())));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(value.mediaType())).contentLength(value.size())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(value.name(), java.nio.charset.StandardCharsets.UTF_8)
                                .build().toString())
                .header("X-Content-Type-Options", "nosniff").cacheControl(CacheControl.noStore()).body(body);
    }

    @DeleteMapping("/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID fileId) {
        files.delete(jwt, org, fileId);
    }

    @GetMapping("/{fileId}/favorite")
    boolean isFavorite(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId) {
        return files.isFavorite(jwt, org, fileId);
    }

    @PutMapping("/{fileId}/favorite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void addFavorite(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId) {
        files.addFavorite(jwt, org, fileId);
    }

    @DeleteMapping("/{fileId}/favorite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeFavorite(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @PathVariable UUID fileId) {
        files.removeFavorite(jwt, org, fileId);
    }

    @GetMapping("/favorites")
    List<FileRepository.FileView> getFavorites(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue = "0") @Min(0) int offset) {
        return files.listFavorites(jwt, org, limit, offset);
    }
}
