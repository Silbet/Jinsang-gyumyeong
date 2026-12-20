CREATE TABLE password_reset (
    member_id BIGINT NOT NULL PRIMARY KEY,
    token_digest VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    password_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issued_at_ms BIGINT NOT NULL,
    expires_at_ms BIGINT NOT NULL,
    CONSTRAINT fk_password_reset_member FOREIGN KEY (member_id) REFERENCES app_user(id) ON DELETE CASCADE
) ENGINE=InnoDB;
