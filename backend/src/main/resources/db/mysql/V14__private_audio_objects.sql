-- Keep consent for both backends. Only external originals omit the blob.
ALTER TABLE recorded_audio_blob
  MODIFY source_bytes LONGBLOB NULL,
  ADD COLUMN object_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT ck_audio_backend CHECK ((source_bytes IS NULL) <> (object_sha256 IS NULL));

-- Detached rows are staged uploads or pending deletions, including account withdrawal.
CREATE TABLE private_audio_object (
  object_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  bucket VARCHAR(63) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  asset_id BIGINT NULL UNIQUE,
  reservation BINARY(32) NULL UNIQUE,
  retry_at DATETIME(3) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  INDEX pending_objects (asset_id, retry_at),
  FOREIGN KEY (asset_id) REFERENCES audio_asset(id) ON DELETE SET NULL
) ENGINE=InnoDB;
