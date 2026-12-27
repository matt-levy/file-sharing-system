package com.example.filesharing.platform.mail;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** At-least-once delivery: only a token hash is persisted; every retry creates a new token. */
@Component
public class InvitationDeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(InvitationDeliveryWorker.class);
    private final JdbcTemplate db;
    private final JavaMailSender mail;
    private final String frontend, from;
    private final SecureRandom random = new SecureRandom();
    private final Map<InvitationDeliverySource.Kind, InvitationDeliverySource> sources;
    private record Work(UUID id, UUID invitationId, UUID lease, InvitationDeliverySource.Kind kind) { }

    InvitationDeliveryWorker(JdbcTemplate db, JavaMailSender mail, List<InvitationDeliverySource> sources,
            @Value("${app.invitation.frontend-url}") String frontend, @Value("${app.invitation.from}") String from) {
        this.db=db; this.mail=mail; this.frontend=frontend; this.from=from;
        this.sources=sources.stream().collect(Collectors.toUnmodifiableMap(InvitationDeliverySource::kind, Function.identity()));
    }

    @Scheduled(fixedDelayString="${app.invitation.delivery-interval-ms:5000}", initialDelayString="${app.invitation.delivery-initial-delay-ms:5000}")
    public void processNext() {
        db.update("UPDATE invitation_delivery SET status='FAILED',lease_id=NULL,lease_expires_at=NULL,updated_at=now() WHERE status='SENDING' AND lease_expires_at<now() AND attempts>=5");
        UUID lease=UUID.randomUUID();
        var jobs=db.query("""
                UPDATE invitation_delivery SET status='SENDING',lease_id=?,lease_expires_at=now()+interval '5 minutes',attempts=attempts+1,updated_at=now()
                WHERE id=(SELECT id FROM invitation_delivery WHERE attempts<5 AND ((status='PENDING' AND next_attempt_at<=now()) OR
                    (status='SENDING' AND lease_expires_at<now())) ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING id,invitation_id,kind
                """, (rs,n) -> new Work(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),lease,InvitationDeliverySource.Kind.valueOf(rs.getString(3))),lease);
        if (jobs.isEmpty()) return;
        Work job=jobs.getFirst();
        try {
            byte[] raw=new byte[32]; random.nextBytes(raw);
            String token=Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            InvitationDeliverySource source=sources.get(job.kind());
            if (source == null) throw new IllegalStateException("Missing delivery source");
            var prepared=source.prepare(job.invitationId(),hash,job.id(),job.lease());
            if (prepared.isEmpty()) { complete(job,"CANCELLED"); return; }
            var data=prepared.get();
            SimpleMailMessage message=new SimpleMailMessage();
            message.setFrom(from); message.setTo(data.recipient()); message.setSubject(data.subject());
            message.setText(data.instruction()+frontend+"/#"+data.fragment()+"="+token);
            mail.send(message);
            complete(job,"SENT");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } catch (Exception failure) {
            log.warn("Invitation delivery failed; retry will be scheduled if attempts remain");
            db.update("""
                    UPDATE invitation_delivery SET status=CASE WHEN attempts>=5 THEN 'FAILED' ELSE 'PENDING' END,
                    lease_id=NULL,lease_expires_at=NULL,next_attempt_at=now()+make_interval(secs => LEAST(300, 10 * (1 << LEAST(attempts,5)))),updated_at=now()
                    WHERE id=? AND lease_id=? AND status='SENDING'
                    """,job.id(),job.lease());
        }
    }

    private void complete(Work job, String status) {
        db.update("UPDATE invitation_delivery SET status=?,lease_id=NULL,lease_expires_at=NULL,updated_at=now() WHERE id=? AND lease_id=? AND status='SENDING'",status,job.id(),job.lease());
    }
}
