package com.example.filesharing.file;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import com.example.filesharing.platform.mail.InvitationDeliveryWorker;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;

@SpringBootTest(properties = {"management.health.mail.enabled=false", "app.invitation.delivery-initial-delay-ms=3600000"})
@Transactional
@EnabledIfEnvironmentVariable(named="RUN_POSTGRES_TESTS", matches="true")
class SharePostgresTest {
    @Autowired JdbcTemplate db;
    @Autowired ShareService shares;
    @Autowired ShareRateLimiter limits;
    @Autowired InvitationDeliveryWorker deliveryWorker;
    @MockitoBean JavaMailSender mail;
    private static final String ISSUER = "https://example.test";

    @BeforeEach void isolateQueue() { db.update("UPDATE invitation_delivery SET next_attempt_at=now()+interval '1 day' WHERE status='PENDING'"); }

    private Jwt jwt(String subject, String email, boolean verified) {
        return Jwt.withTokenValue("test").header("alg","none").issuer(ISSUER).subject(subject)
                .claim("email", email).claim("email_verified", verified).build();
    }

    @Test
    void rateLimitCountsAttemptsInIndependentTransactions() {
        String key=UUID.randomUUID().toString();
        assertThat(limits.allow(key, 2)).isTrue();
        assertThat(limits.allow(key, 2)).isTrue();
        assertThat(limits.allow(key, 2)).isFalse();
    }

    @Test
    void revokedShareIsNotDeliveredFromQueue() {
        UUID org=UUID.randomUUID(), user=UUID.randomUUID(), file=UUID.randomUUID(), version=UUID.randomUUID();
        String subject=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject,email) VALUES (?,?,?,?)",user,ISSUER,subject,"owner@example.test");
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Sharing test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)",file,org,"report.pdf",user);
        db.update("INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by,storage_version_id) VALUES (?,?,?,1,?,4,'application/pdf','AVAILABLE',?,'immutable')",version,org,file,version.toString(),user);
        Jwt owner=jwt(subject,"owner@example.test",true);
        shares.create(owner,org,file,version,"recipient@example.test",Instant.now().plus(1,ChronoUnit.DAYS));
        UUID id=shares.list(owner,org).getFirst().id();
        shares.revoke(owner,org,id);
        deliveryWorker.processNext();
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,id)).isEqualTo("CANCELLED");
        verify(mail,never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void verifiedMatchingRecipientCanAccessOnlyAvailableUnrevokedVersion() {
        UUID org=UUID.randomUUID(), user=UUID.randomUUID(), file=UUID.randomUUID(), version=UUID.randomUUID();
        String subject=UUID.randomUUID().toString();
        db.update("INSERT INTO app_user(id,issuer,subject,email) VALUES (?,?,?,?)",user,ISSUER,subject,"owner@example.test");
        db.update("INSERT INTO organization(id,name) VALUES (?,?)",org,"Sharing test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'OWNER')",org,user);
        db.update("INSERT INTO stored_file(id,organization_id,name,created_by) VALUES (?,?,?,?)",file,org,"report.pdf",user);
        db.update("""
                INSERT INTO file_version(id,organization_id,file_id,version_number,object_key,size_bytes,media_type,scan_status,uploaded_by,storage_version_id)
                VALUES (?,?,?,1,?,4,'application/pdf','AVAILABLE',?,'immutable-1')
                """,version,org,file,version.toString(),user);
        Jwt owner=jwt(subject,"owner@example.test",true);
        assertThatThrownBy(() -> shares.create(jwt(UUID.randomUUID().toString(),"other@example.test",true),org,file,version,
                "recipient@example.test",Instant.now().plus(1,ChronoUnit.DAYS))).isInstanceOf(ResponseStatusException.class);
        shares.create(owner,org,file,version,"recipient@example.test",Instant.now().plus(1,ChronoUnit.DAYS));
        deliveryWorker.processNext();
        var captured=ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(captured.capture());
        String message=captured.getValue().getText();
        String token=message.substring(message.indexOf("#share=")+7);
        Jwt recipient=jwt(UUID.randomUUID().toString(),"recipient@example.test",true);
        assertThatThrownBy(() -> shares.access(jwt(UUID.randomUUID().toString(),"other@example.test",true),token))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> shares.access(jwt(UUID.randomUUID().toString(),"recipient@example.test",false),token))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(shares.access(recipient,token).storageVersion()).isEqualTo("immutable-1");
        var share=shares.list(owner,org).getFirst();
        assertThat(share.downloads()).isEqualTo(1);
        assertThat(shares.history(owner,org,share.id())).hasSize(1);
        assertThatThrownBy(() -> shares.history(jwt(UUID.randomUUID().toString(),"other@example.test",true),org,share.id()))
                .isInstanceOf(ResponseStatusException.class);
        UUID recipientUser=UUID.randomUUID();
        db.update("INSERT INTO app_user(id,issuer,subject,email) VALUES (?,?,?,?)",recipientUser,ISSUER,recipient.getSubject(),"recipient@example.test");
        db.update("INSERT INTO organization_membership(organization_id,user_id,role_code) VALUES (?,?,'MEMBER')",org,recipientUser);
        assertThatThrownBy(() -> shares.access(recipient,token)).isInstanceOf(ResponseStatusException.class);
        assertThat(shares.history(owner,org,share.id())).hasSize(1);
        db.update("UPDATE organization_membership SET removed_at=now() WHERE organization_id=? AND user_id=?",org,recipientUser);
        db.update("UPDATE invitation_delivery SET status='PENDING',next_attempt_at=now() WHERE invitation_id=?",share.id());
        deliveryWorker.processNext();
        verify(mail,times(1)).send(any(SimpleMailMessage.class));
        assertThat(db.queryForObject("SELECT status FROM invitation_delivery WHERE invitation_id=?",String.class,share.id())).isEqualTo("SENT");
        assertThat(shares.access(recipient,token).storageVersion()).isEqualTo("immutable-1");
        db.update("UPDATE file_sharing_invitation SET created_at=now()-interval '2 days',expires_at=now()-interval '1 day' WHERE id=?",share.id());
        assertThatThrownBy(() -> shares.access(recipient,token)).isInstanceOf(ResponseStatusException.class);
        db.update("UPDATE file_sharing_invitation SET expires_at=now()+interval '1 day' WHERE id=?",share.id());
        db.update("UPDATE file_version SET scan_status='REJECTED' WHERE id=?",version);
        assertThatThrownBy(() -> shares.access(recipient,token)).isInstanceOf(ResponseStatusException.class);
        db.update("UPDATE file_version SET scan_status='AVAILABLE' WHERE id=?",version);
        db.update("UPDATE stored_file SET deleted_at=now() WHERE id=?",file);
        assertThatThrownBy(() -> shares.access(recipient,token)).isInstanceOf(ResponseStatusException.class);
        db.update("UPDATE stored_file SET deleted_at=NULL WHERE id=?",file);
        shares.revoke(owner,org,share.id());
        assertThatThrownBy(() -> shares.access(recipient,token)).isInstanceOf(ResponseStatusException.class);
        assertThat(shares.history(owner,org,share.id())).hasSize(2);
        db.update("UPDATE organization_membership SET removed_at=now() WHERE organization_id=? AND user_id=?",org,user);
        assertThatThrownBy(() -> shares.list(owner,org)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> shares.history(owner,org,share.id())).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> shares.create(owner,org,file,version,"recipient@example.test",Instant.now().plus(1,ChronoUnit.DAYS)))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> shares.list(jwt(UUID.randomUUID().toString(),"other@example.test",true),org))
                .isInstanceOf(ResponseStatusException.class);
    }
}
