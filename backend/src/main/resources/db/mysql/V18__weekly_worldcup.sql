CREATE TABLE worldcup_entry (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    season_week VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    season_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT NOT NULL,
    winner_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    runner_up_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uq_worldcup_entry_member UNIQUE (season_week, season_code, member_id),
    INDEX idx_worldcup_entry_season (season_week, season_code, winner_code),
    INDEX idx_worldcup_entry_member (member_id),
    CONSTRAINT fk_worldcup_entry_member FOREIGN KEY (member_id) REFERENCES app_user (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE worldcup_match_pick (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    entry_id BIGINT NOT NULL,
    season_week VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    season_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    round_size TINYINT NOT NULL,
    winner_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    loser_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    CONSTRAINT chk_worldcup_pick_round CHECK (round_size IN (16, 8, 4, 2)),
    INDEX idx_worldcup_pick_winner (season_week, season_code, winner_code),
    INDEX idx_worldcup_pick_loser (season_week, season_code, loser_code),
    INDEX idx_worldcup_pick_entry (entry_id),
    CONSTRAINT fk_worldcup_pick_entry FOREIGN KEY (entry_id) REFERENCES worldcup_entry (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
