CREATE TABLE file_folder (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id),
    parent_id uuid,
    name varchar(200) NOT NULL CHECK (length(trim(name)) > 0),
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (organization_id, id),
    UNIQUE NULLS NOT DISTINCT (organization_id, parent_id, name),
    FOREIGN KEY (organization_id, parent_id) REFERENCES file_folder(organization_id, id),
    FOREIGN KEY (organization_id, created_by) REFERENCES organization_membership(organization_id, user_id)
);
CREATE INDEX file_folder_parent_idx ON file_folder(organization_id, parent_id, name);
ALTER TABLE stored_file ADD COLUMN folder_id uuid;
ALTER TABLE stored_file ADD CONSTRAINT stored_file_folder_fk
    FOREIGN KEY (organization_id, folder_id) REFERENCES file_folder(organization_id, id);
CREATE INDEX stored_file_folder_idx ON stored_file(organization_id, folder_id, created_at DESC) WHERE deleted_at IS NULL;
