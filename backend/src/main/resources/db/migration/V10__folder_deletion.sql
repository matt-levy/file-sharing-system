ALTER TABLE file_folder ADD COLUMN deleted_at timestamptz;
ALTER TABLE file_folder DROP CONSTRAINT file_folder_organization_id_parent_id_name_key;
CREATE UNIQUE INDEX file_folder_active_name_idx
    ON file_folder (organization_id, parent_id, name) NULLS NOT DISTINCT WHERE deleted_at IS NULL;
