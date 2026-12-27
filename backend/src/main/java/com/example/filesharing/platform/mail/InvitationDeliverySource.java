package com.example.filesharing.platform.mail;

import java.util.Optional;
import java.util.UUID;

/** A business module validates its invitation and atomically installs the new token hash. */
public interface InvitationDeliverySource {
    enum Kind { MEMBERSHIP, SHARE }
    record Message(String recipient, String subject, String fragment, String instruction) { }
    Kind kind();
    Optional<Message> prepare(UUID invitationId, byte[] tokenHash, UUID deliveryId, UUID leaseId);
}
