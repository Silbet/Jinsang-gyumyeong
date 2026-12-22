-- D-004: 분석 선점 시 고정한 판단 기준 버전을 대본 리비전에 보존해 기술 재시도에도 동일 버전을 유지한다.
ALTER TABLE transcript_revision
  ADD COLUMN rule_version VARCHAR(32) NULL;
