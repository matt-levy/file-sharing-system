package com.example.filesharing.platform.storage;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "management.health.mail.enabled=false")
@EnabledIfEnvironmentVariable(named = "RUN_STORAGE_TESTS", matches = "true")
class ObjectStorageIntegrationTest {
    @Autowired
    ObjectStorage storage;

    @Test
    void writesRandomTenantScopedVersionAndReadsOnlyExplicitVersion() throws Exception {
        UUID tenant = UUID.randomUUID();
        byte[] bytes = "storage integration test".getBytes(StandardCharsets.UTF_8);
        var stored = storage.put(tenant, new ByteArrayInputStream(bytes), bytes.length, "text/plain");
        assertThat(stored.key()).startsWith(tenant + "/");
        assertThat(stored.versionId()).isNotBlank();
        String replacementVersion;
        try (S3Client client = S3Client.builder().region(Region.of("us-east-1"))
                .endpointOverride(URI.create(System.getenv("STORAGE_ENDPOINT"))).forcePathStyle(true).build()) {
            var replacement = client.putObject(
                    PutObjectRequest.builder().bucket("filesharing-private").key(stored.key()).build(),
                    RequestBody.fromString("replacement"));
            assertThat(replacement.versionId()).isNotEqualTo(stored.versionId());
            replacementVersion = replacement.versionId();
        }
        try (var stream = storage.read(stored)) {
            assertThat(stream.readAllBytes()).isEqualTo(bytes);
        }
        assertThatThrownBy(() -> storage.read(new ObjectStorage.StoredObject(stored.key(), null)))
                .isInstanceOf(IllegalArgumentException.class);
        storage.delete(stored);
        assertThatThrownBy(() -> storage.read(stored)).isInstanceOf(RuntimeException.class);
        var replacement = new ObjectStorage.StoredObject(stored.key(), replacementVersion);
        try (var stream = storage.read(replacement)) {
            assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("replacement");
        }
        storage.delete(replacement);
    }
}
