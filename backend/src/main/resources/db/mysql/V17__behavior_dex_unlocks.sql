CREATE TABLE behavior_dex_unlock (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    member_id BIGINT NOT NULL,
    behavior_code VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    unlocked_via VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    unlocked_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uq_behavior_dex_member_code UNIQUE (member_id, behavior_code),
    CONSTRAINT chk_behavior_dex_via CHECK (unlocked_via IN ('QUIZ', 'ANALYSIS')),
    INDEX idx_behavior_dex_member (member_id),
    CONSTRAINT fk_behavior_dex_member FOREIGN KEY (member_id) REFERENCES app_user (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
