package com.example.filesharing.file;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = { "app.files.scan-interval-ms=3600000", "app.files.scan-initial-delay-ms=3600000" })
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class FileQuotaConcurrencyTest {
    @Autowired
    JdbcTemplate db;
    @Autowired
    FileRepository files;
    @Autowired
    ApplicationContext context;

    @Test
    void fileApiIsDisabledByDefault() {
        assertThat(context.getBeansOfType(FileController.class)).isEmpty();
        assertThat(context.getBeansOfType(FileProcessingWorker.class)).isEmpty();
        assertThat(context.getBeansOfType(DeletedVersionCleaner.class)).isEmpty();
    }

    @Test
    void concurrentReservationsCannotExceedQuota() throws Exception {
        UUID org = UUID.randomUUID(), user = UUID.randomUUID();
        String subject = UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)", user, "https://example.test", subject);
        db.update("INSERT INTO organization(id,name,storage_quota_bytes) VALUES (?,? ,10)", org, "Concurrency test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')", org,
                user);
        Jwt token = Jwt.withTokenValue("test").header("alg", "none").issuer("https://example.test").subject(subject)
                .build();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> reserve(start, token, org));
            var second = executor.submit(() -> reserve(start, token, org));
            start.countDown();
            assertThat(first.get() + second.get()).isEqualTo(1);
        }
        assertThat(db.queryForObject("SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=?",
                Long.class, org)).isEqualTo(7);
    }

    private int reserve(CountDownLatch start, Jwt token, UUID org) throws Exception {
        start.await();
        try {
            files.reserve(token, org, null, "test.pdf", 7);
            return 1;
        } catch (ResponseStatusException expected) {
            assertThat(expected.getStatusCode().value()).isEqualTo(413);
            return 0;
        }
    }
}
