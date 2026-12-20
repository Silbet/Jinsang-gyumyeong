CREATE TABLE social_identity (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id BIGINT NOT NULL,
    provider VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    subject VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_social_provider_subject (provider, subject),
    UNIQUE KEY uk_social_member_provider (member_id, provider),
    CONSTRAINT fk_social_identity_member FOREIGN KEY (member_id) REFERENCES app_user (id) ON DELETE CASCADE
) ENGINE=InnoDB;
