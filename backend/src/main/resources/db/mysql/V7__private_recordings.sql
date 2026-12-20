-- D-001. 동의가 확인된 수신본만 이 저장소에서 전사한다. 기존 음성에 동의를 추정하지 않는다.
CREATE TABLE recorded_audio_blob (
  audio_asset_id BIGINT PRIMARY KEY,
  source_bytes LONGBLOB NOT NULL,
  stt_consent_at DATETIME(3) NOT NULL,
  CONSTRAINT fk_blob_asset FOREIGN KEY (audio_asset_id) REFERENCES audio_asset(id) ON DELETE CASCADE,
  CONSTRAINT ck_blob_size CHECK (OCTET_LENGTH(source_bytes) BETWEEN 1 AND 26214400)
) ENGINE=InnoDB;
