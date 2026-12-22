-- 회원 탈퇴와 독립적으로 외부 삭제를 마칠 수 있도록 회원·녹음 FK를 두지 않는다.
CREATE TABLE external_cleanup (
    job_id CHAR(36) PRIMARY KEY,
    endpoint_hash CHAR(64) NOT NULL,
    upload_hash CHAR(64),
    transcript_id VARCHAR(128),
    before_id VARCHAR(128),
    attempts INT NOT NULL DEFAULT 0,
    due_ms BIGINT,
    created_ms BIGINT NOT NULL
);
CREATE INDEX ix_external_due ON external_cleanup(endpoint_hash, due_ms);
CREATE INDEX ix_external_id ON external_cleanup(endpoint_hash, transcript_id);
