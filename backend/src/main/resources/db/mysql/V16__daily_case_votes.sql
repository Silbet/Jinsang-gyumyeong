CREATE TABLE daily_case_vote (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    case_date DATE NOT NULL,
    case_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    stage TINYINT NOT NULL,
    member_id BIGINT NOT NULL,
    verdict VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uq_daily_case_vote_member UNIQUE (case_date, case_code, stage, member_id),
    CONSTRAINT chk_daily_case_vote_stage CHECK (stage IN (1, 2)),
    CONSTRAINT chk_daily_case_vote_verdict CHECK (verdict IN ('CUSTOMER', 'EMPLOYEE', 'BOTH', 'NEITHER')),
    INDEX idx_daily_case_vote_tally (case_date, case_code, stage, verdict),
    INDEX idx_daily_case_vote_member (member_id),
    CONSTRAINT fk_daily_case_vote_member FOREIGN KEY (member_id) REFERENCES app_user (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
