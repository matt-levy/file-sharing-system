CREATE TABLE app_user (
    id uuid PRIMARY KEY,
    issuer text NOT NULL,
    subject text NOT NULL,
    email text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (issuer, subject)
);

CREATE TABLE organization (
    id uuid PRIMARY KEY,
    name varchar(200) NOT NULL CHECK (length(trim(name)) > 0),
    storage_quota_bytes bigint NOT NULL DEFAULT 1073741824 CHECK (storage_quota_bytes > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE app_role (
    code varchar(32) PRIMARY KEY
);
CREATE TABLE permission (
    code varchar(64) PRIMARY KEY
);
CREATE TABLE role_permission (
    role_code varchar(32) NOT NULL REFERENCES app_role(code),
    permission_code varchar(64) NOT NULL REFERENCES permission(code),
    PRIMARY KEY (role_code, permission_code)
);
INSERT INTO app_role(code) VALUES ('OWNER'), ('ADMINISTRATOR'), ('MEMBER');
INSERT INTO permission(code) VALUES ('ORGANIZATION_MANAGE'), ('MEMBER_MANAGE'), ('FILE_READ'), ('FILE_WRITE'), ('FILE_SHARE'), ('AUDIT_READ');
INSERT INTO role_permission(role_code, permission_code)
SELECT 'OWNER', code FROM permission;
INSERT INTO role_permission(role_code, permission_code)
SELECT 'ADMINISTRATOR', code FROM permission WHERE code <> 'ORGANIZATION_MANAGE';
INSERT INTO role_permission(role_code, permission_code) VALUES ('MEMBER', 'FILE_READ'), ('MEMBER', 'FILE_WRITE'), ('MEMBER', 'FILE_SHARE');

CREATE TABLE organization_membership (
    organization_id uuid NOT NULL REFERENCES organization(id),
    user_id uuid NOT NULL REFERENCES app_user(id),
    role_code varchar(32) NOT NULL REFERENCES app_role(code),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, user_id)
);
CREATE INDEX membership_user_idx ON organization_membership(user_id, organization_id);

CREATE TABLE membership_invitation (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id),
    email text NOT NULL,
    role_code varchar(32) NOT NULL REFERENCES app_role(code),
    token_hash bytea NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    accepted_at timestamptz,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (organization_id, created_by) REFERENCES organization_membership(organization_id, user_id),
    CHECK (expires_at > created_at)
);
CREATE INDEX membership_invitation_org_idx ON membership_invitation(organization_id);

CREATE TABLE stored_file (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id),
    name varchar(255) NOT NULL CHECK (length(trim(name)) > 0),
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    deleted_at timestamptz,
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, created_by) REFERENCES organization_membership(organization_id, user_id)
);
CREATE INDEX stored_file_org_idx ON stored_file(organization_id, created_at DESC) WHERE deleted_at IS NULL;

CREATE TABLE file_version (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    file_id uuid NOT NULL,
    version_number integer NOT NULL CHECK (version_number > 0),
    object_key text NOT NULL UNIQUE,
    size_bytes bigint NOT NULL CHECK (size_bytes >= 0),
    media_type varchar(255) NOT NULL,
    scan_status varchar(16) NOT NULL CHECK (scan_status IN ('PENDING', 'CLEAN', 'INFECTED', 'ERROR')),
    uploaded_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (organization_id, file_id) REFERENCES stored_file(organization_id, id),
    FOREIGN KEY (organization_id, uploaded_by) REFERENCES organization_membership(organization_id, user_id),
    UNIQUE (organization_id, file_id, version_number)
);
CREATE INDEX file_version_file_idx ON file_version(organization_id, file_id, version_number DESC);

CREATE TABLE external_recipient (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id),
    email text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (organization_id, id)
);
CREATE UNIQUE INDEX recipient_email_org_idx ON external_recipient(organization_id, lower(email));

CREATE TABLE file_sharing_invitation (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    file_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    token_hash bytea NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    verified_at timestamptz,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (organization_id, file_id) REFERENCES stored_file(organization_id, id),
    FOREIGN KEY (organization_id, recipient_id) REFERENCES external_recipient(organization_id, id),
    FOREIGN KEY (organization_id, created_by) REFERENCES organization_membership(organization_id, user_id),
    CHECK (expires_at > created_at)
);
CREATE INDEX file_invitation_file_idx ON file_sharing_invitation(organization_id, file_id);

CREATE TABLE audit_event (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id),
    actor_user_id uuid REFERENCES app_user(id),
    event_type varchar(100) NOT NULL,
    resource_id uuid,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    details jsonb NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX audit_org_time_idx ON audit_event(organization_id, occurred_at DESC);
