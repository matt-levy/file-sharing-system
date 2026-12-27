ALTER TABLE file_version DROP CONSTRAINT file_version_scan_status_check;
-- Legacy rows do not contain an immutable object version and must not become downloadable.
UPDATE file_version SET scan_status = CASE WHEN scan_status = 'PENDING' THEN 'PENDING_UPLOAD' ELSE 'FAILED' END;
ALTER TABLE file_version ADD CONSTRAINT file_version_scan_status_check
  CHECK (scan_status IN ('PENDING_UPLOAD', 'UPLOADED', 'SCANNING', 'AVAILABLE', 'REJECTED', 'FAILED'));
ALTER TABLE file_version ADD COLUMN storage_version_id text;
ALTER TABLE file_version ADD COLUMN scan_attempts integer NOT NULL DEFAULT 0 CHECK (scan_attempts >= 0);
ALTER TABLE file_version ADD COLUMN lease_id uuid;
ALTER TABLE file_version ADD COLUMN lease_expires_at timestamptz;
ALTER TABLE file_version ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE file_version ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE file_version ADD CONSTRAINT file_version_scan_requires_storage_version
  CHECK (scan_status NOT IN ('UPLOADED', 'SCANNING', 'AVAILABLE', 'REJECTED') OR (storage_version_id IS NOT NULL AND storage_version_id <> ''));
ALTER TABLE file_version ADD CONSTRAINT file_version_lease_consistency
  CHECK ((scan_status = 'SCANNING' AND lease_id IS NOT NULL AND lease_expires_at IS NOT NULL) OR
         (scan_status <> 'SCANNING' AND lease_id IS NULL AND lease_expires_at IS NULL));
CREATE INDEX file_version_processing_idx ON file_version(scan_status, lease_expires_at, created_at);
