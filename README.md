# File sharing application: work in progress

This repository contains an independently buildable React/Vite frontend and Spring Boot backend. The local Compose configuration supports organization-scoped PDF and PNG file management, OIDC authentication, and invitations. It is a local MVP, **not production-ready**. See [the implementation checklist](IMPLEMENTATION_CHECKLIST.md).

## Local setup

Requires Docker Desktop or Docker Engine with Compose. Create an untracked `.env` in the repository root with your own local-only values:

```dotenv
DB_PASSWORD=replace-with-a-local-password
KEYCLOAK_ADMIN_USERNAME=replace-with-a-local-admin-name
KEYCLOAK_ADMIN_PASSWORD=replace-with-a-different-local-password
STORAGE_ROOT_USER=replace-with-a-local-storage-admin-name
STORAGE_ROOT_PASSWORD=replace-with-a-strong-local-storage-admin-password
STORAGE_APP_USER=replace-with-a-different-local-storage-user-name
STORAGE_APP_PASSWORD=replace-with-a-different-strong-local-storage-password
STORAGE_RECONCILER_USER=replace-with-a-separate-local-reconciler-name
STORAGE_RECONCILER_PASSWORD=replace-with-a-separate-strong-local-password
```

Run `docker compose up --build`, then open http://localhost:5173. Keycloak is at http://localhost:8180 and the backend is at http://localhost:18080 (override with `BACKEND_HOST_PORT`). Mailpit is at http://localhost:8025: use it to receive registration verification emails and invitations. The local Keycloak realm is for development only. Existing realms created before email verification was enabled must be updated in Keycloak's admin console (enable Verify Email and configure SMTP host `mail`, port `1025`, and a sender address); realm import does not update existing realms.

The health endpoint is `/actuator/health`, OpenAPI JSON is `/v3/api-docs`, and Swagger UI is `/swagger-ui.html` on the backend. Health and API documentation are public in this development configuration. Other unimplemented paths are denied. Stop with `docker compose down`; `docker compose down -v` also removes local database and identity data. The local Keycloak realm is imported only when it does not already exist; changing its JSON may require resetting the Keycloak data volume (which deletes local identities).

## Development without application containers

Install Java 21, Maven 3.9+, Node.js 22, PostgreSQL 16, and an OIDC identity provider. Start PostgreSQL and Keycloak with `docker compose up -d db identity`, or provide equivalent services. Compose publishes PostgreSQL on host port 15432 by default; set `DB_HOST_PORT` to change it. The backend reads `DB_URL` (default `jdbc:postgresql://localhost:15432/filesharing`), `DB_USERNAME` (default `filesharing`), and required `DB_PASSWORD`. Compose's `.env` is not automatically exported to a separately launched backend; set `DB_PASSWORD` in that terminal. Run `mvn verify` and `mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=18080` in `backend`. In `frontend`, run `npm ci`, `npm run build`, and `npm run dev`. Vite proxies `/api` and `/actuator` to localhost:18080.

Backend identity settings are `OIDC_ISSUER` (default `http://localhost:8180/realms/filesharing`), `OIDC_JWK_SET_URI` (default issuer's `/protocol/openid-connect/certs`) and `OIDC_AUDIENCE` (default `file-sharing-api`). Compose changes only the JWK URL to use the internal Keycloak service; the issuer remains the browser-visible URL. Frontend build-time settings are `VITE_OIDC_URL`, `VITE_OIDC_REALM`, and `VITE_OIDC_CLIENT_ID`; their defaults match the local realm. The Nginx frontend image proxies `/api` and `/actuator` to the Compose service named `backend`; independent deployment requires equivalent same-origin reverse-proxy configuration.

## Boundaries and decisions

The backend accepts stateless OAuth 2.0 bearer access tokens and validates signature, issuer, expiration, subject, and audience. CSRF protection is disabled only because this API uses bearer tokens and no cookie or session authentication. Organization queries join the validated issuer and subject to an active membership. Organization creation atomically creates an owner membership and an audit event. Members may list members; owners may change roles or remove members; administrators may remove members with the MEMBER role only. An organization row lock serializes membership changes to protect the last owner. Removed membership rows remain for historical references but are excluded from authorization. Role changes, removals and invitation operations create audit events. Owners can invite members and administrators; administrators can invite members. Invitations expire after seven days, can be revoked, store a hash of the random token, and require a matching verified email from the authenticated identity. No feature may rely on the current UI for authorization.

Invitations are queued in the same transaction as creation. A worker retries delivery up to five times with backoff and recovers expired leases; authorized managers can retry failed deliveries from the interface. Only token hashes are stored. Each attempt generates a new token, so if messages arrive out of order, use the latest link. Delivery is at-least-once, not guaranteed exactly once. Membership-invitation rate limiting remains outstanding.

The Flyway migration models organizations, users, memberships, roles, permissions, files, versions, invitations, external recipients, and audit events. Composite foreign keys prevent file versions and sharing invitations from crossing organization boundaries. These tables are a foundation, not proof that future application operations are tenant-safe. Migrations have been exercised against PostgreSQL 16. Hibernate validates rather than creates schema.

The home page lists your organizations. Open one to navigate between its Files and Members pages. Expand folders in the tree to see their files; large folders have a “Load more files” control. Move files and folders by dragging them onto a folder in the tree, or choose Move and select a destination in the tree. Files can also be uploaded directly into a folder; pre-existing files remain in the root. Only empty folders can be deleted, and folder records are retained for historical references. Folder creation, rename, movement and deletion require the organization's `FILE_WRITE` permission, and database foreign keys prevent assigning files or subfolders across organizations. The explorer supports folder-scoped search, sorting by name or date, and displays quota usage including versions awaiting cleanup. Star files to save personal favorites; the Favorites view shows them across folders. Favorites do not grant access, and deleted files are excluded. Favorite records remain if a membership is removed and become visible again if that membership is restored.

`mvn verify` runs controller tests. Set `RUN_POSTGRES_TESTS=true` and the `DB_*` variables to a disposable PostgreSQL database to run migration-backed tests. CI configures a disposable PostgreSQL service and runs the browser and storage/scanner tests in a separate Compose project. Mock JWTs in the database tests exercise authorization routing; they do not verify real issuer signatures. For browser testing, install Playwright's Chromium with `npx playwright install chromium` and run `npm run test:e2e` in `frontend`. It checks registration, invitations, PNG and PDF uploads and scanning, versioning, sharing, recipient verification, download, revocation, deletion, and cross-organization denial. The tests create accounts and files; use a separate Compose project for disposable data:

```sh
docker compose stop
docker compose -p filesharing-verification -f compose.yaml -f compose.test.yaml up -d --build
# Run npm run test:e2e from frontend after services are ready.
docker compose -p filesharing-verification -f compose.yaml -f compose.test.yaml --profile test run --rm --no-deps storage-test
docker compose -p filesharing-verification -f compose.yaml -f compose.test.yaml down
docker compose up -d
```

The storage test verifies real object cleanup, quota release, isolated permissions, immutable versions and the live ClamAV scanner. The test project's volumes persist after `down`.

The storage service is not exposed on a host port. Its initializer creates a private versioned bucket and a separate application identity without bucket-list permission. The backend uses the AWS SDK credential provider chain, `AWS_REGION`, `STORAGE_BUCKET`, and optional `STORAGE_ENDPOINT`; omit the endpoint for AWS S3 and provide an appropriately scoped IAM role. `SMTP_HOST`, `SMTP_PORT`, `INVITATION_FROM`, and `INVITATION_FRONTEND_URL` configure invitation delivery. Configure authenticated, encrypted SMTP and an HTTPS frontend in deployed environments. The local storage service image is AGPL-licensed; assess its license for your intended use.

The local file dashboard supports upload, version history, download and deletion. The previously verified format is a narrowly defined PNG subset. It validates structure and complete stream lengths and scans the immutable object version before download. A failed earlier browser fixture revealed that the original PDF signature check accepted malformed content; the fixture itself did not conform to the official EICAR test-file specification. Five previously available versions were quarantined and revalidated, and all were rejected. See [the investigation and security policy](docs/file-processing-security.md) for evidence and the supported PNG policy.

PDF support is enabled in the local stack alongside PNG. The PDFBox-based policy requires a strict, single-revision PDF with one to 1,000 pages, at most 20 MiB of input, and at most 64 MiB of decoded streams. Encrypted PDFs, forms, annotations, embedded files, scripts, actions and other interactive content are rejected. Files that cannot be parsed or inspected are rejected; successful structural validation and malware scanning do not prove a document harmless. PDFs still pass through the same immutable-version scanning lifecycle as PNG files.

External file sharing is enabled in loopback-only local Compose and disabled by default for independently launched applications. Compose sets `APP_SHARES_ENABLED=true` and builds the frontend with `VITE_ENABLE_SHARING=true`. A share is tied to a specific available version and requires an authenticated recipient with a verified matching email, an unexpired and unrevoked token, and an undeleted, still-available file. The database stores only a hash of the random token. Creation and verification attempts are rate-limited per authenticated identity. Download history records authorization attempts that passed these checks, not proof that the client received the complete file. Revocation or deletion stops subsequent requests; a download already started can finish. Account-level limits, email delivery monitoring and production abuse controls require further review before deployment.

Failed file processing is retried automatically up to three times; an authorized member can retry a failed stored version from the dashboard. Rejected content cannot be retried this way, and every retry repeats validation and scanning. Scanner readiness failures and processing errors emit token-free warnings.

The file view reports upload size or quota failures, connection failures, and expired sessions. If a periodic file or share refresh fails, use Retry; the warning clears when a refresh succeeds. Share invitations report rate limiting and prevent repeated submission while a request is in flight.

Uploads reserve quota and hold a database row lock while the object is written. A separate, restricted storage identity reconciles abandoned reservations and exact object keys after a one-hour grace period; it rechecks reconciled keys daily. Deleted versions are removed by a retryable worker, which waits for active scanning to finish. Quota is released after storage deletion is confirmed. Independently launched applications and frontend builds keep file features disabled unless explicitly configured; Compose enables them only for the loopback-bound local stack.

When the experimental worker is enabled for controlled testing, it checks scanner availability and the signature database timestamp before and after each scan; the default maximum age is 168 hours and can be changed with `SCANNER_MAX_SIGNATURE_AGE_HOURS`. Failed checks prevent availability, and the application health endpoint reports scanner readiness. An external monitoring system is still needed to poll health and alert operators.

Downloads stream through the authenticated backend after an authorization check; no presigned download URLs are issued. Revocation or deletion blocks subsequent requests, but an already-started download can complete. Responses are attachments and disable caching. Short-lived direct URLs, if added later, would remain usable until their expiration unless the storage provider or its credentials revoke them.

Keycloak's authorization-code flow with PKCE is used for local development. A Cognito deployment will require a Cognito user pool and public application client, a configured API audience and access-token claims, HTTPS, matching backend issuer/JWK/audience settings, and replacing or adapting the Keycloak-specific frontend client to a Cognito-compatible OIDC client. Cognito access-token audience behavior must be validated against the selected client configuration before deployment. No cloud resources are provisioned by this project.

Never deploy the local realm or its settings as production identity infrastructure. Before commercial use, complete and independently review file authorization, format validation, object cleanup and storage isolation, malware quarantine recovery, external recipient verification, reliable invitation delivery, audit integrity, secure secrets management, rate limiting, and the remaining unchecked requirements.
