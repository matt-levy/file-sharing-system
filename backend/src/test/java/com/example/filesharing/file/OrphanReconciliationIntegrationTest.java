package com.example.filesharing.file;

import com.example.filesharing.platform.storage.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"app.files.cleanup-enabled=true","app.files.cleanup-initial-delay-ms=3600000","management.health.mail.enabled=false"})
@EnabledIfEnvironmentVariable(named="RUN_STORAGE_TESTS",matches="true")
class OrphanReconciliationIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired ObjectStorage storage;
    @Autowired OrphanReconciler reconciler;
    @Autowired DeletedVersionCleaner deletedCleaner;
    @Test void cleansUnrecordedVersionsAndReclaimsReservedQuota() {
        UUID org=UUID.randomUUID(), user=UUID.randomUUID(), file=UUID.randomUUID(), version=UUID.randomUUID();
        String key=org+"/"+version;
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)",user,"https://test.invalid",user.toString());
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Reconciliation test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)",file,org,"test.png",user);
        byte[] data="orphan".getBytes(StandardCharsets.US_ASCII);
        db.update("INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by) VALUES (?,?,?,1,?,?,'application/octet-stream','PENDING_UPLOAD',?)",version,org,file,key,data.length,user);
        var first=storage.put(key,new ByteArrayInputStream(data),data.length,"application/octet-stream");
        var second=storage.put(key,new ByteArrayInputStream(data),data.length,"application/octet-stream");
        db.update("UPDATE file_version SET updated_at='1900-01-01' WHERE id=?",version);
        reconciler.reconcileOne();
        assertThatThrownBy(()->storage.read(first)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->storage.read(second)).isInstanceOf(RuntimeException.class);
        assertThat(db.queryForObject("SELECT purged_at IS NOT NULL FROM file_version WHERE id=?",Boolean.class,version)).isTrue();
        assertThat(db.queryForObject("SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=? AND purged_at IS NULL",Long.class,org)).isZero();
        reconciler.reconcileOne();
    }
    @Test void deletedRecordedVersionIsRemovedBeforeQuotaIsReleased() {
        UUID org=UUID.randomUUID(),user=UUID.randomUUID(),file=UUID.randomUUID(),version=UUID.randomUUID();
        String key=org+"/"+version;
        byte[] data="deleted fixture".getBytes(StandardCharsets.US_ASCII);
        db.update("INSERT INTO app_user(id,issuer,subject) VALUES (?,?,?)",user,"https://test.invalid",user.toString());
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Deletion cleanup test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)",file,org,"test.png",user);
        var object=storage.put(key,new ByteArrayInputStream(data),data.length,"application/octet-stream");
        db.update("INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by,storage_version_id) VALUES (?,?,?,1,?,?,'application/octet-stream','REJECTED',?,?)",version,org,file,key,data.length,user,object.versionId());
        db.update("UPDATE stored_file SET deleted_at='1900-01-01' WHERE id=?",file);
        deletedCleaner.cleanOne();
        assertThatThrownBy(()->storage.read(object)).isInstanceOf(RuntimeException.class);
        assertThat(db.queryForObject("SELECT COALESCE(sum(size_bytes),0) FROM file_version WHERE organization_id=? AND purged_at IS NULL",Long.class,org)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM file_version WHERE id=?",Long.class,version)).isEqualTo(1);
    }
}
