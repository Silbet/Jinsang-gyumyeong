-- 보완 대본(v2~v3)의 기준 버전과 멱등 요청 키·지문을 저장해 지연·중복 보완을 방지한다.
ALTER TABLE transcript_revision
  ADD COLUMN base_version INT NULL,
  ADD COLUMN request_key VARCHAR(64) NULL,
  ADD COLUMN request_fingerprint CHAR(64) NULL,
  ADD UNIQUE KEY uk_revision_request (session_id, request_key),
  ADD CONSTRAINT ck_revision_supplement_meta CHECK (
    (base_version IS NULL AND request_key IS NULL AND request_fingerprint IS NULL)
    OR (version_no >= 2 AND base_version = version_no - 1 AND request_key IS NOT NULL AND request_fingerprint IS NOT NULL)
  );
