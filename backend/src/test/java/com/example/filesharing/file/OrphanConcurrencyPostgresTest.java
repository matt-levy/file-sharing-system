package com.example.filesharing.file;

import com.example.filesharing.platform.scanning.MalwareScanner;
import com.example.filesharing.platform.storage.ObjectStorage;
import com.example.filesharing.platform.storage.OrphanObjectStorage;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"app.files.cleanup-enabled=true","app.files.cleanup-initial-delay-ms=3600000","app.files.worker-enabled=true","app.files.scan-initial-delay-ms=3600000","management.health.mail.enabled=false"})
@EnabledIfEnvironmentVariable(named="RUN_POSTGRES_TESTS",matches="true")
class OrphanConcurrencyPostgresTest {
    @Autowired JdbcTemplate db;
    @Autowired FileRepository files;
    @Autowired FileUploadWriter writer;
    @Autowired OrphanReconciler reconciler;
    @Autowired FileProcessingWorker worker;
    @Autowired DeletedVersionCleaner cleaner;
    @MockitoBean ObjectStorage storage;
    @MockitoBean OrphanObjectStorage orphans;
    @MockitoBean MalwareScanner scanner;

    @Test void aLockedInFlightUploadCannotBeReconciled() throws Exception {
        UUID org=UUID.randomUUID(),user=UUID.randomUUID(); String subject=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)",user,"https://test.invalid",subject);
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Upload race test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        Jwt jwt=Jwt.withTokenValue("test").header("alg","none").issuer("https://test.invalid").subject(subject).build();
        var reserved=files.reserve(jwt,org,null,"test.png",3);
        db.update("UPDATE file_version SET updated_at='1900-01-01' WHERE id=?",reserved.versionId());
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        when(storage.put(any(String.class),any(),anyLong(),any())).thenAnswer(inv->{ entered.countDown(); if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); return new ObjectStorage.StoredObject(inv.getArgument(0),"version-1"); });
        try(var executor=Executors.newSingleThreadExecutor()) {
            var upload=executor.submit(()->{writer.write(reserved,new MockMultipartFile("file","test.png","image/png",new byte[3])); return null;});
            try {
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                reconciler.reconcileOne();
                verify(orphans,never()).deleteAllVersionsOfExactKey(reserved.key());
            } finally { release.countDown(); }
            upload.get(10,TimeUnit.SECONDS);
        }
        assertThat(db.queryForObject("SELECT scan_status FROM file_version WHERE id=?",String.class,reserved.versionId())).isEqualTo("UPLOADED");
    }

    @Test void cleanupWaitsForActiveScanThenRecoversExpiredDeletedLease() throws Exception {
        UUID org=UUID.randomUUID(),user=UUID.randomUUID(),file=UUID.randomUUID(),version=UUID.randomUUID();
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)",user,"https://test.invalid",user.toString());
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Scan race test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)",file,org,"sample.png",user);
        var buffer=new ByteArrayOutputStream(); ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",buffer); byte[] png=buffer.toByteArray();
        String key=org+"/"+version;
        db.update("INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by,storage_version_id,created_at) VALUES (?,?,?,1,?,?,'application/octet-stream','UPLOADED',?,?,'1900-01-01')",version,org,file,key,png.length,user,"immutable");
        when(storage.read(any())).thenAnswer(inv->new ByteArrayInputStream(png));
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(scanner.scan(any(),anyLong())).thenAnswer(inv->{entered.countDown(); if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); return MalwareScanner.Result.CLEAN;});
        try(var executor=Executors.newSingleThreadExecutor()) {
            var task=executor.submit(()->{worker.processNext(); return null;});
            try {
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                db.update("UPDATE stored_file SET deleted_at='1970-01-01' WHERE id=?",file);
                cleaner.cleanOne();
                verify(storage,never()).delete(new ObjectStorage.StoredObject(key,"immutable"));
            } finally { release.countDown(); }
            task.get(10,TimeUnit.SECONDS);
        }
        db.update("UPDATE file_version SET lease_expires_at=now()-interval '1 second' WHERE id=?",version);
        cleaner.cleanOne();
        verify(storage).delete(new ObjectStorage.StoredObject(key,"immutable"));
        assertThat(db.queryForObject("SELECT purged_at IS NOT NULL FROM file_version WHERE id=?",Boolean.class,version)).isTrue();
    }
}
