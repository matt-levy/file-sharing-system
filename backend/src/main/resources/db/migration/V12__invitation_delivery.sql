CREATE TABLE invitation_delivery (
    id uuid PRIMARY KEY,
    kind varchar(16) NOT NULL CHECK (kind IN ('MEMBERSHIP', 'SHARE')),
    invitation_id uuid NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'CANCELLED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    lease_id uuid,
    lease_expires_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(kind, invitation_id),
    CHECK ((status = 'SENDING' AND lease_id IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status <> 'SENDING' AND lease_id IS NULL AND lease_expires_at IS NULL))
);
CREATE INDEX invitation_delivery_ready_idx ON invitation_delivery(status, next_attempt_at, lease_expires_at);
