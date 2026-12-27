ALTER TABLE file_version ADD COLUMN processing_reason varchar(32);
ALTER TABLE file_version ADD CONSTRAINT file_version_processing_reason_check
    CHECK (processing_reason IS NULL OR processing_reason IN ('UNSUPPORTED_CONTENT', 'MALWARE_DETECTED', 'PROCESSING_ERROR'));
