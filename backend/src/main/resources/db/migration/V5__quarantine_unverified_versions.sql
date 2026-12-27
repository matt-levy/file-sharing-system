-- Every formerly available version predates structural validation. Requeue it for
-- validation while the file API and processing worker remain disabled by default.
INSERT INTO audit_event (id, organization_id, actor_user_id, event_type, resource_id)
SELECT gen_random_uuid(), organization_id, uploaded_by, 'FILE_REVALIDATION_REQUIRED', id
FROM file_version WHERE scan_status = 'AVAILABLE';

UPDATE file_version
SET scan_status = 'UPLOADED', scan_attempts = 0, next_attempt_at = now(), updated_at = now()
WHERE scan_status = 'AVAILABLE';
