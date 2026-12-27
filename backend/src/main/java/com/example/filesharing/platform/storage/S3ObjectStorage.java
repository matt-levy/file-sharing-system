package com.example.filesharing.platform.storage;

import java.io.InputStream;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

@Component
class S3ObjectStorage implements ObjectStorage {
    private final S3Client client;
    private final String bucket;

    S3ObjectStorage(@Value("${app.storage.endpoint:}") String endpoint,
            @Value("${app.storage.region:us-east-1}") String region,
            @Value("${app.storage.bucket:filesharing-private}") String bucket) {
        var builder = S3Client.builder().region(Region.of(region))
                .overrideConfiguration(config -> config.apiCallTimeout(java.time.Duration.ofMinutes(10)));
        if (!endpoint.isBlank())
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        this.client = builder.build();
        this.bucket = bucket;
    }

    @Override
    public StoredObject put(UUID organizationId, InputStream data, long size, String contentType) {
        return put(organizationId + "/" + UUID.randomUUID(), data, size, contentType);
    }

    @Override
    public StoredObject put(String key, InputStream data, long size, String contentType) {
        var result = client.putObject(
                PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                RequestBody.fromInputStream(data, size));
        if (result.versionId() == null || result.versionId().isBlank() || "null".equals(result.versionId()))
            throw new IllegalStateException("Private storage must have object versioning enabled");
        return new StoredObject(key, result.versionId());
    }

    @Override
    public InputStream read(StoredObject object) {
        if (object.versionId() == null || object.versionId().isBlank() || "null".equals(object.versionId()))
            throw new IllegalArgumentException("Object version is required");
        return client.getObject(
                GetObjectRequest.builder().bucket(bucket).key(object.key()).versionId(object.versionId()).build());
    }

    @Override
    public void delete(StoredObject object) {
        if (object.versionId() == null || object.versionId().isBlank() || "null".equals(object.versionId()))
            throw new IllegalArgumentException("Object version is required");
        client.deleteObject(
                DeleteObjectRequest.builder().bucket(bucket).key(object.key()).versionId(object.versionId()).build());
    }
}
