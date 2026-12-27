package com.example.filesharing.platform.storage;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.assertj.core.api.Assertions.*;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@SpringBootTest(properties={"app.files.cleanup-enabled=true","app.files.cleanup-initial-delay-ms=3600000","management.health.mail.enabled=false"})
@EnabledIfEnvironmentVariable(named="RUN_STORAGE_TESTS",matches="true")
class OrphanStorageIntegrationTest {
    @Autowired ObjectStorage storage;
    @Autowired OrphanObjectStorage reconciler;
    @Test void exactKeyReconciliationPreservesNearbyKeysAndIsIdempotent() throws Exception {
        String key=UUID.randomUUID()+"/"+UUID.randomUUID();
        byte[] bytes="fixture".getBytes(StandardCharsets.US_ASCII);
        var first=storage.put(key,new ByteArrayInputStream(bytes),bytes.length,"application/octet-stream");
        var second=storage.put(key,new ByteArrayInputStream(bytes),bytes.length,"application/octet-stream");
        var other=storage.put(key+"-unrelated",new ByteArrayInputStream(bytes),bytes.length,"application/octet-stream");
        try {
            try(var normal=S3Client.builder().region(Region.US_EAST_1).endpointOverride(URI.create(System.getenv("STORAGE_ENDPOINT"))).forcePathStyle(true).build()) {
                assertThatThrownBy(()->normal.listObjectVersions(ListObjectVersionsRequest.builder().bucket("filesharing-private").prefix(key).build())).isInstanceOfSatisfying(S3Exception.class,e -> assertThat(e.statusCode()).isEqualTo(403));
            }
            var credentials=AwsBasicCredentials.create(System.getenv("STORAGE_RECONCILER_USER"),System.getenv("STORAGE_RECONCILER_PASSWORD"));
            try(var restricted=S3Client.builder().region(Region.US_EAST_1).endpointOverride(URI.create(System.getenv("STORAGE_ENDPOINT"))).forcePathStyle(true).credentialsProvider(StaticCredentialsProvider.create(credentials)).build()) {
                assertThatThrownBy(()->restricted.getObject(GetObjectRequest.builder().bucket("filesharing-private").key(other.key()).versionId(other.versionId()).build())).isInstanceOfSatisfying(S3Exception.class,e -> assertThat(e.statusCode()).isEqualTo(403));
            }
            reconciler.deleteAllVersionsOfExactKey(key);
            reconciler.deleteAllVersionsOfExactKey(key);
            assertThatThrownBy(()->storage.read(first)).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(()->storage.read(second)).isInstanceOf(RuntimeException.class);
            try(var input=storage.read(other)) { assertThat(input.readAllBytes()).isEqualTo(bytes); }
        } finally { storage.delete(other); }
    }
    @Test void reconcilesLegacyUuidOnlyKey() {
        String key=UUID.randomUUID().toString(); byte[] bytes="legacy".getBytes(StandardCharsets.US_ASCII);
        var object=storage.put(key,new ByteArrayInputStream(bytes),bytes.length,"application/octet-stream");
        reconciler.deleteAllVersionsOfExactKey(key);
        assertThatThrownBy(()->storage.read(object)).isInstanceOf(RuntimeException.class);
    }
}
