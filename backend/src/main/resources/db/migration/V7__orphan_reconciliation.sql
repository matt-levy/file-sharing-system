ALTER TABLE file_version ADD COLUMN orphan_checked_at timestamptz;
CREATE INDEX file_version_orphan_candidates ON file_version(updated_at) WHERE storage_version_id IS NULL AND scan_status IN ('PENDING_UPLOAD','FAILED');
