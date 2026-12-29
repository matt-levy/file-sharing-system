CREATE TABLE file_favorite (
    organization_id uuid NOT NULL,
    user_id uuid NOT NULL,
    file_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, user_id, file_id),
    FOREIGN KEY (organization_id, user_id)
        REFERENCES organization_membership (organization_id, user_id),
    FOREIGN KEY (organization_id, file_id)
        REFERENCES stored_file (organization_id, id)
);

CREATE INDEX file_favorite_user_created_idx
    ON file_favorite (organization_id, user_id, created_at DESC);
