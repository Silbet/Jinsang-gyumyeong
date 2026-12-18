-- 진상규명 v0.8 · 2026-12-16 · MySQL 8.4 신규 개발 스키마 제안
-- 팀 기능 명세 40건, 비기능 검토 9건. 테이블 9 / 열 88 / 외래 키 10.
-- V1 개발 DB에 새 도메인 테이블만 추가합니다. 기존 도메인 스키마와 혼용하지 않습니다.
-- 외부 API recordId = analysis_session.id. P1 테스트 대본은 사용자 저장 경로와 분리합니다.
-- 상태 전이, 로그인과 소유권, 원본의 실제 삭제, 인용 화자는 서비스가 확인합니다.

CREATE TABLE `app_user` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '회원 번호',
  `email` VARCHAR(254) NOT NULL COMMENT '로그인 이메일. 서버에서 공백 제거와 정규화 후 저장',
  `password_hash` VARCHAR(255) NOT NULL COMMENT '비밀번호 단방향 해시',
  `status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE 또는 DELETING',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '가입 시각',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '변경 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_user_email (email),
  CONSTRAINT ck_user_status CHECK (status IN ('ACTIVE','DELETING'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='회원';

CREATE TABLE `analysis_session` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '분석 건 번호',
  `owner_id` BIGINT NOT NULL COMMENT '소유 회원 번호',
  `upload_request_key` VARCHAR(64) NOT NULL COMMENT '회원별 최초 전송 멱등 키',
  `upload_fingerprint` CHAR(64) NOT NULL COMMENT '전송 본문 지문. 같은 키의 다른 요청을 구분',
  `status` VARCHAR(24) NOT NULL DEFAULT 'RECEIVING' COMMENT 'RECEIVING / STORED / PROCESSING / NEEDS_ROLE / NEEDS_INFO / COMPLETED / FAILED / LIMIT_REACHED / DELETING',
  `current_version` INT NOT NULL DEFAULT 0 COMMENT '현재 대본 버전, 0은 없음',
  `recorded_at` DATETIME(3) NOT NULL COMMENT '기기에서 녹음을 시작한 시각. UTC로 정규화',
  `title` VARCHAR(100) NULL COMMENT '기록 제목',
  `saved_at` DATETIME(3) NULL COMMENT '수신 완료 후 자동 기록 시각; 최종 판정 완료 시각은 결과 updated_at',
  `error_code` VARCHAR(50) NULL COMMENT '전사 등 작업 실패 코드. 원문 제외',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성 시각',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '상태 변경 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_session_upload (owner_id, upload_request_key),
  KEY ix_session_history (owner_id, saved_at, id),
  KEY ix_session_work (status, updated_at),
  CONSTRAINT ck_session_status CHECK (status IN ('RECEIVING','STORED','PROCESSING','NEEDS_ROLE','NEEDS_INFO','COMPLETED','FAILED','LIMIT_REACHED','DELETING')),
  CONSTRAINT ck_session_version CHECK (current_version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='분석 기록';

CREATE TABLE `audio_asset` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '음성 번호',
  `session_id` BIGINT NOT NULL COMMENT '부모 분석 건',
  `storage_key` VARCHAR(255) NOT NULL COMMENT '비공개 객체 저장소 키',
  `original_filename` VARCHAR(255) NULL COMMENT '다운로드 표시 파일명, 경로가 아님',
  `mime_type` VARCHAR(100) NOT NULL COMMENT '원본 MIME',
  `size_bytes` BIGINT NOT NULL COMMENT '원본 크기 (바이트)',
  `duration_ms` INT NULL COMMENT '녹음 길이 (밀리초), 확인 전 NULL',
  `status` VARCHAR(16) NOT NULL DEFAULT 'STAGED' COMMENT 'STAGED (수신 중), ACTIVE (수신 완료), DELETING',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '등록 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_audio_session (session_id),
  UNIQUE KEY uk_audio_storage (storage_key),
  CONSTRAINT ck_audio_status CHECK (status IN ('STAGED','ACTIVE','DELETING')),
  CONSTRAINT ck_audio_size CHECK (size_bytes > 0),
  CONSTRAINT ck_audio_duration CHECK (duration_ms IS NULL OR duration_ms >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='원본 음성';

CREATE TABLE `transcript_revision` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '대본 버전 ID',
  `session_id` BIGINT NOT NULL COMMENT '분석 건 번호',
  `version_no` INT NOT NULL COMMENT '분석 건 내 버전 순번',
  `user_speaker` VARCHAR(8) NULL COMMENT '사용자 본인 화자 A/B; 불확실하면 NULL',
  `employee_speaker` VARCHAR(8) NULL COMMENT '직원 화자 A/B; 고객은 반대 화자',
  `context_redacted` TEXT NULL COMMENT '사용자가 관찰한 상황 설명. 가림 처리 후 저장, 원본 인용 금지',
  `mask_state` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / AUTO / REVIEWED, 대기 중 분석 금지',
  `confirmed_at` DATETIME(3) NULL COMMENT '최초 전송 전 사용자 검토 또는 유보 후 보완 확인 시각',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '생성 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_revision_version (session_id, version_no),
  UNIQUE KEY uk_revision_session (id, session_id),
  CONSTRAINT ck_revision_mask CHECK (mask_state IN ('PENDING','AUTO','REVIEWED')),
  CONSTRAINT ck_revision_version CHECK (version_no >= 1),
  CONSTRAINT ck_revision_user CHECK (user_speaker IS NULL OR user_speaker IN ('A','B')),
  CONSTRAINT ck_revision_employee CHECK (employee_speaker IS NULL OR employee_speaker IN ('A','B'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='대본 버전';

CREATE TABLE `utterance` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '발언 번호',
  `revision_id` BIGINT NOT NULL COMMENT '대본 버전 ID',
  `seq_no` INT NOT NULL COMMENT '발언 순서',
  `speaker` VARCHAR(8) NOT NULL COMMENT 'A/B/UNKNOWN',
  `redacted_text` TEXT NOT NULL COMMENT '가림 처리한 발언. 가림 전 값을 따로 복제하지 않음',
  `origin` VARCHAR(16) NOT NULL COMMENT 'STT / AUDIO_AI / CORRECTED / MANUAL (유보 시 추가)',
  `review_status` VARCHAR(16) NOT NULL COMMENT 'UNREVIEWED / CONFIRMED / UNCERTAIN',
  `mask_mode` VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT 'NONE / AUTO / MANUAL / ADJUSTED, 자동·직접·오탐 수정 구분',
  `start_ms` INT NULL COMMENT '원본 발언 시작 시각',
  `end_ms` INT NULL COMMENT '원본 발언 종료 시각',
  `confidence` DECIMAL(5,4) NULL COMMENT 'STT 신뢰도, 제공 시',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_utterance_seq (revision_id, seq_no),
  UNIQUE KEY uk_utterance_revision (id, revision_id),
  CONSTRAINT ck_utterance_mask CHECK (mask_mode IN ('NONE','AUTO','MANUAL','ADJUSTED')),
  CONSTRAINT ck_utterance_seq CHECK (seq_no >= 1),
  CONSTRAINT ck_utterance_speaker CHECK (speaker IN ('A','B','UNKNOWN')),
  CONSTRAINT ck_utterance_origin CHECK (origin IN ('STT','AUDIO_AI','CORRECTED','MANUAL')),
  CONSTRAINT ck_utterance_review CHECK (review_status IN ('UNREVIEWED','CONFIRMED','UNCERTAIN')),
  CONSTRAINT ck_utterance_time CHECK ((start_ms IS NULL AND end_ms IS NULL) OR (start_ms IS NOT NULL AND end_ms IS NOT NULL AND start_ms >= 0 AND end_ms >= start_ms)),
  CONSTRAINT ck_utterance_manual CHECK (origin <> 'MANUAL' OR (start_ms IS NULL AND end_ms IS NULL AND confidence IS NULL)),
  CONSTRAINT ck_utterance_conf CHECK (confidence IS NULL OR confidence BETWEEN 0 AND 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='개별 발언';

CREATE TABLE `analysis_result` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '분석 시도 번호',
  `session_id` BIGINT NOT NULL COMMENT '분석 건 번호 (대본과 일치)',
  `revision_id` BIGINT NOT NULL COMMENT '사용한 대본 버전 ID',
  `attempt_no` TINYINT NOT NULL COMMENT '최초 1, 보완 재분석 2 또는 3',
  `request_key` VARCHAR(64) NOT NULL COMMENT '분석 건 내 멱등 키',
  `request_fingerprint` CHAR(64) NOT NULL COMMENT '대본 버전 및 입력의 지문. 재전송 충돌 검증',
  `status` VARCHAR(16) NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED / RUNNING / SUCCEEDED / FAILED',
  `disposition` VARCHAR(16) NULL COMMENT '정상 응답의 구분 FINAL / DEFERRED',
  `final_session_id` BIGINT GENERATED ALWAYS AS (CASE WHEN disposition = 'FINAL' THEN session_id ELSE NULL END) STORED COMMENT 'FINAL이면 session_id, 아니면 NULL; 한 기록에 최종 판정은 최대 하나',
  `employee_level` VARCHAR(8) NULL COMMENT '직원 NONE / MILD / CAUTION / SEVERE, 유보는 NULL',
  `customer_level` VARCHAR(8) NULL COMMENT '고객 NONE / MILD / CAUTION / SEVERE, 유보는 NULL',
  `verdict` VARCHAR(8) NULL COMMENT '서버 판정 NEITHER / EMPLOYEE / CUSTOMER / BOTH, 주의부터 반영',
  `summary` VARCHAR(500) NULL COMMENT '결과 요약',
  `empathy_text` TEXT NULL COMMENT '공감 위로',
  `assessments_json` JSON NULL COMMENT '행동 유형·평가 키·대상·근거 ID 및 이유. 주의 시 선택 nicknameCode와 nicknameVersion',
  `response_json` JSON NULL COMMENT '대응 조언과 예시 문장',
  `missing_context_json` JSON NULL COMMENT '유보 사유 및 필요한 보완 정보',
  `model_name` VARCHAR(100) NULL COMMENT '모델명',
  `prompt_version` VARCHAR(32) NULL COMMENT '프롬프트 버전',
  `error_code` VARCHAR(50) NULL COMMENT '기술 오류 코드',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '시도 생성 시각',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '최종 판정 또는 작업 상태 변경 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_result_attempt (session_id, attempt_no),
  UNIQUE KEY uk_result_request (session_id, request_key),
  UNIQUE KEY uk_result_revision (id, revision_id),
  UNIQUE KEY uk_result_final (final_session_id),
  KEY ix_result_work (status, updated_at),
  KEY ix_result_revision_session (revision_id, session_id),
  CONSTRAINT ck_result_attempt CHECK (attempt_no BETWEEN 1 AND 3),
  CONSTRAINT ck_result_status CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED')),
  CONSTRAINT ck_result_employee CHECK (employee_level IS NULL OR employee_level IN ('NONE','MILD','CAUTION','SEVERE')),
  CONSTRAINT ck_result_customer CHECK (customer_level IS NULL OR customer_level IN ('NONE','MILD','CAUTION','SEVERE')),
  CONSTRAINT ck_result_shape CHECK (
    (status <> 'SUCCEEDED' AND disposition IS NULL AND employee_level IS NULL AND customer_level IS NULL AND verdict IS NULL)
    OR
    (status = 'SUCCEEDED' AND disposition IS NOT NULL AND (
       (disposition = 'DEFERRED' AND employee_level IS NULL AND customer_level IS NULL AND verdict IS NULL AND missing_context_json IS NOT NULL)
       OR
       (disposition = 'FINAL' AND employee_level IS NOT NULL AND customer_level IS NOT NULL AND verdict IS NOT NULL
        AND missing_context_json IS NULL AND summary IS NOT NULL AND empathy_text IS NOT NULL
        AND assessments_json IS NOT NULL AND response_json IS NOT NULL)
    ))
  ),
  CONSTRAINT ck_result_verdict CHECK (verdict IS NULL OR verdict =
    CASE
      WHEN employee_level IN ('CAUTION','SEVERE') AND customer_level IN ('CAUTION','SEVERE') THEN 'BOTH'
      WHEN employee_level IN ('CAUTION','SEVERE') THEN 'EMPLOYEE'
      WHEN customer_level IN ('CAUTION','SEVERE') THEN 'CUSTOMER'
      ELSE 'NEITHER'
    END)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='분석 시도 및 최종 판정';

CREATE TABLE `analysis_evidence` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '근거 번호',
  `result_id` BIGINT NOT NULL COMMENT '분석 결과 번호',
  `utterance_id` BIGINT NOT NULL COMMENT '발언 번호',
  `revision_id` BIGINT NOT NULL COMMENT '두 참조가 공유하는 대본 버전',
  `assessment_key` VARCHAR(64) NOT NULL COMMENT 'assessments_json의 평가 식별자',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_evidence (result_id, assessment_key, utterance_id),
  KEY ix_evidence_result (result_id, revision_id),
  KEY ix_evidence_utterance (utterance_id, revision_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='판단 근거';

CREATE TABLE `chat_message` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '메시지 번호',
  `result_id` BIGINT NOT NULL COMMENT '최종 분석 결과 번호',
  `seq_no` INT NOT NULL COMMENT '결과 내 메시지 순서',
  `turn_key` VARCHAR(64) NOT NULL COMMENT '동일 질문·답변 묶음',
  `role` VARCHAR(16) NOT NULL COMMENT 'USER / ASSISTANT',
  `content` TEXT NULL COMMENT '해당 건의 질문 또는 답변. 개인정보 가림 후 저장',
  `status` VARCHAR(16) NOT NULL COMMENT 'PENDING / SUCCEEDED / FAILED',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '메시지 생성 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_chat_seq (result_id, seq_no),
  UNIQUE KEY uk_chat_turn (result_id, turn_key, role),
  CONSTRAINT ck_chat_role CHECK (role IN ('USER','ASSISTANT')),
  CONSTRAINT ck_chat_status CHECK (status IN ('PENDING','SUCCEEDED','FAILED')),
  CONSTRAINT ck_chat_seq CHECK (seq_no >= 1),
  CONSTRAINT ck_chat_content CHECK (status <> 'SUCCEEDED' OR content IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='후속 상담 (P3)';

CREATE TABLE `password_reset_token` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '토큰 번호',
  `user_id` BIGINT NOT NULL COMMENT '회원 번호',
  `token_hash` CHAR(64) NOT NULL COMMENT '고엔트로피 일회성 토큰 해시 (원문 저장 금지)',
  `expires_at` DATETIME(3) NOT NULL COMMENT '만료 시각',
  `used_at` DATETIME(3) NULL COMMENT '사용 시각; NULL이면 미사용',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '발급 시각',
  PRIMARY KEY (`id`),
  UNIQUE KEY uk_reset_token (token_hash),
  KEY ix_reset_user (user_id, expires_at),
  CONSTRAINT ck_reset_expiry CHECK (expires_at > created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='비밀번호 재설정 (P3)';

ALTER TABLE `analysis_session` ADD CONSTRAINT fk_v07_1 FOREIGN KEY (owner_id) REFERENCES `app_user` (id) ON DELETE RESTRICT;
ALTER TABLE `audio_asset` ADD CONSTRAINT fk_v07_2 FOREIGN KEY (session_id) REFERENCES `analysis_session` (id) ON DELETE RESTRICT;
ALTER TABLE `transcript_revision` ADD CONSTRAINT fk_v07_3 FOREIGN KEY (session_id) REFERENCES `analysis_session` (id) ON DELETE RESTRICT;
ALTER TABLE `utterance` ADD CONSTRAINT fk_v07_4 FOREIGN KEY (revision_id) REFERENCES `transcript_revision` (id) ON DELETE RESTRICT;
ALTER TABLE `analysis_result` ADD CONSTRAINT fk_v07_5 FOREIGN KEY (revision_id, session_id) REFERENCES `transcript_revision` (id, session_id) ON DELETE RESTRICT;
ALTER TABLE `analysis_result` ADD CONSTRAINT fk_v07_6 FOREIGN KEY (session_id) REFERENCES `analysis_session` (id) ON DELETE RESTRICT;
ALTER TABLE `analysis_evidence` ADD CONSTRAINT fk_v07_7 FOREIGN KEY (result_id, revision_id) REFERENCES `analysis_result` (id, revision_id) ON DELETE RESTRICT;
ALTER TABLE `analysis_evidence` ADD CONSTRAINT fk_v07_8 FOREIGN KEY (utterance_id, revision_id) REFERENCES `utterance` (id, revision_id) ON DELETE RESTRICT;
ALTER TABLE `chat_message` ADD CONSTRAINT fk_v07_9 FOREIGN KEY (result_id) REFERENCES `analysis_result` (id) ON DELETE RESTRICT;
ALTER TABLE `password_reset_token` ADD CONSTRAINT fk_v07_10 FOREIGN KEY (user_id) REFERENCES `app_user` (id) ON DELETE RESTRICT;

