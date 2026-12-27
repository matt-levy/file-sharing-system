ALTER TABLE file_version ADD CONSTRAINT file_version_org_file_id_unique UNIQUE (organization_id, file_id, id);
ALTER TABLE file_sharing_invitation ADD COLUMN file_version_id uuid;
-- Legacy rows did not identify a version and must never grant access.
UPDATE file_sharing_invitation SET revoked_at = COALESCE(revoked_at, now());
ALTER TABLE file_sharing_invitation ADD CONSTRAINT share_version_fk
    FOREIGN KEY (organization_id, file_id, file_version_id) REFERENCES file_version (organization_id, file_id, id);
ALTER TABLE file_sharing_invitation ADD CONSTRAINT share_version_required CHECK (file_version_id IS NOT NULL OR revoked_at IS NOT NULL);
CREATE TABLE share_rate_limit (
    bucket_key bytea PRIMARY KEY,
    window_start timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL CHECK (attempts > 0)
);
CREATE TABLE share_download_event (
    id uuid PRIMARY KEY,
    share_id uuid NOT NULL REFERENCES file_sharing_invitation(id),
    occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX share_download_event_share_idx ON share_download_event(share_id, occurred_at DESC);
