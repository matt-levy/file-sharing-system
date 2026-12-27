package com.example.filesharing.platform.storage;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest;

@Component
@ConditionalOnProperty(name = "app.files.cleanup-enabled", havingValue = "true")
class S3OrphanObjectStorage implements OrphanObjectStorage {
    private final S3Client client;
    private final String bucket;

    S3OrphanObjectStorage(@Value("${app.storage.endpoint:}") String endpoint,
            @Value("${app.storage.region:us-east-1}") String region,
            @Value("${app.storage.bucket:filesharing-private}") String bucket,
            @Value("${STORAGE_RECONCILER_USER}") String user,
            @Value("${STORAGE_RECONCILER_PASSWORD}") String password) {
        if (user.isBlank() || password.isBlank())
            throw new IllegalArgumentException("Reconciler credentials required");
        var builder = S3Client.builder().region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(user, password)))
                .overrideConfiguration(c -> c.apiCallTimeout(java.time.Duration.ofMinutes(10)));
        if (!endpoint.isBlank())
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        this.client = builder.build();
        this.bucket = bucket;
    }

    @Override
    public void deleteAllVersionsOfExactKey(String key) {
        if (!key.matches("(?:[0-9a-fA-F-]{36}/)?[0-9a-fA-F-]{36}"))
            throw new IllegalArgumentException("Invalid reconciliation key");
        var pages = client
                .listObjectVersionsPaginator(ListObjectVersionsRequest.builder().bucket(bucket).prefix(key).build());
        for (var page : pages) {
            for (var version : page.versions())
                if (key.equals(version.key()))
                    delete(key, version.versionId());
            for (var marker : page.deleteMarkers())
                if (key.equals(marker.key()))
                    delete(key, marker.versionId());
        }
    }

    private void delete(String key, String version) {
        if (version == null || version.isBlank() || version.equals("null"))
            throw new IllegalStateException("Unversioned object cannot be reconciled automatically");
        client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).versionId(version).build());
    }
}
