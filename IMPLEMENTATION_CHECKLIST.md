# MVP implementation checklist

## Local product and reliability work

- [x] Verify clearer upload and sharing failures, refresh recovery and removed-member sharing denial with PostgreSQL and browser tests
- [x] Folder rename, file sorting, quota visibility and clearer processing feedback
- [x] Processing recovery and actionable, secret-safe operational signals
- [x] Resilient local invitation delivery without storing invitation tokens in plaintext
- [x] Expand automated backend, browser and CI coverage for these changes (GitHub Actions configuration added; hosted execution not yet verified)

- [x] PostgreSQL domain schema and migration verification
- [x] Initial domain migration with tenant-scoped foreign keys
- [ ] OIDC authentication and local identity provider; Cognito configuration
- [x] Resource server JWT signature, issuer, audience, subject and expiration validation configured
- [x] Local Keycloak configuration and login/registration UI added and exercised through the browser
- [ ] Organization creation, membership management, roles and permissions
- [x] Organization creation, membership-scoped list and detail endpoints
- [x] Organization home, separate Files and Members pages, and tenant-scoped nested folders with PostgreSQL and browser coverage
- [x] Explorer tree with files, safe empty-folder deletion and file/folder movement; PostgreSQL and browser tests
- [x] Member listing, role changes, removal, audit events and last-owner protection
- [x] Member invitations with verified-email acceptance, expiration and revocation
- [x] Display names and verified emails in member listings; preserve historical memberships on removal
- [ ] Tenant isolation and cross-organization tests
- [ ] Private object storage, uploads, downloads, versioning and quotas
- [x] Private versioned S3-compatible local bucket and backend storage abstraction
- [x] Storage integration test, explicit version reads and denial of bucket listing for the application identity
- [ ] Malware scanning and quarantine
- [x] ClamAV scanner adapter and local scanner; clean, EICAR and unavailable-scanner tests
- [x] PNG file API and dashboard enabled in local Compose after isolated verification
- [x] Processing states, leased asynchronous scanning, bounded retries and immutable object versions
- [x] File API PostgreSQL tests for tenant isolation, quota, scanner failure and concurrent reservations
- [x] Reconcile abandoned/orphaned uploads and deleted object versions; reclaim quota after confirmed cleanup
- [x] Retryable cleanup of recorded versions after explicit file deletion, with quota release after confirmed deletion
- [x] Cleanup locks the version and skips active scanning; expired deleted scan leases still require recovery
- [x] Reconcile unknown orphaned versions using a separate storage identity and locked reservations
- [x] Strict bounded PNG validation, complete-stream scanner checks, and interrupted-scan lease tests
- [x] Per-scan ClamAV readiness and signature freshness checks, with stale and unavailable scanners failing closed
- [ ] Continuous scanner monitoring and operational alerting
- [x] Investigate failed browser fixture against the official EICAR specification; quarantine and revalidate affected versions
- [x] Verify the corrected PNG-only workflow end to end, including cross-organization denial
- [ ] Full file authorization, concurrency and storage-failure security review before production
- [x] Local external invitations, verified recipient access, expiration and revocation
- [x] Add bounded PDF parsing, reject encryption and interactive/embedded content; PostgreSQL worker tests with mocked scanner pass
- [x] Verify PDF upload, versions, malformed rejection and download with the local scanner in a browser
- [x] Verify external sharing end to end in the browser before enabling it in normal local development
- [x] Implement gated version-specific shares, verified-email authorization, expiration, revocation and database-backed rate limits
- [ ] Complete external sharing security and concurrency review, full API and browser regression coverage
- [ ] Responsive frontend workflows and accessibility
- [ ] Backend and frontend automated tests
- [x] Initial controller authentication and validation tests
- [x] PostgreSQL-backed organization isolation test run locally and added to CI
- [ ] Local services, seed data, CI and operational documentation
- [x] Initial build and test CI workflow

Unchecked items are incomplete and must not be treated as production-ready.
