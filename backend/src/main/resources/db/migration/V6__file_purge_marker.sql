ALTER TABLE file_version ADD COLUMN purged_at timestamptz;
CREATE INDEX file_version_purge_candidates ON file_version(organization_id, file_id) WHERE purged_at IS NULL AND storage_version_id IS NOT NULL;
