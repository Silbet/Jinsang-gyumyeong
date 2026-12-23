CREATE TABLE record_job_gate (id INT PRIMARY KEY) ENGINE=InnoDB;
INSERT INTO record_job_gate VALUES (1);

CREATE TABLE record_job (
    job_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    session_id BIGINT NOT NULL,
    requested_version INT NOT NULL,
    state ENUM('QUEUED','RUNNING','DONE','FAILED') NOT NULL,
    error_code VARCHAR(128),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    changed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    INDEX dispatch_order(state, created_at),
    INDEX recovery(state, changed_at),
    FOREIGN KEY(session_id) REFERENCES analysis_session(id) ON DELETE CASCADE
) ENGINE=InnoDB;
