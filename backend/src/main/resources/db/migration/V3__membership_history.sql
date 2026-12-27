ALTER TABLE organization_membership ADD COLUMN removed_at timestamptz;
ALTER TABLE app_user ADD COLUMN display_name varchar(200);
CREATE INDEX active_memberships_by_user ON organization_membership(user_id, organization_id) WHERE removed_at IS NULL;
