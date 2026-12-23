ALTER TABLE external_cleanup
    MODIFY job_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY endpoint_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY upload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    MODIFY transcript_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    MODIFY before_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin;
