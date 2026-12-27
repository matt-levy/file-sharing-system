package com.example.filesharing.platform.mail;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvitationDeliveryQueue {
    private final JdbcTemplate db;
    public InvitationDeliveryQueue(JdbcTemplate db) { this.db = db; }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(InvitationDeliverySource.Kind kind, UUID invitationId) {
        db.update("INSERT INTO invitation_delivery(id,kind,invitation_id) VALUES (?,?,?)", UUID.randomUUID(), kind.name(), invitationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean retry(InvitationDeliverySource.Kind kind, UUID invitationId) {
        return db.update("UPDATE invitation_delivery SET status='PENDING',attempts=0,next_attempt_at=now(),updated_at=now() WHERE kind=? AND invitation_id=? AND status='FAILED'",kind.name(),invitationId) == 1;
    }
}
