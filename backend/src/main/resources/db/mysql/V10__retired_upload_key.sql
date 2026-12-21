-- 삭제된 녹음의 지연 재전송만 차단한다. 원본·본문 지문·기록 ID는 보관하지 않는다.
CREATE TABLE retired_upload_key (
    owner_id BIGINT NOT NULL,
    key_digest BINARY(32) NOT NULL,
    PRIMARY KEY (owner_id, key_digest),
    CONSTRAINT fk_retired_upload_owner FOREIGN KEY (owner_id) REFERENCES app_user(id) ON DELETE CASCADE
) ENGINE=InnoDB;
