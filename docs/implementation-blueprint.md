# 진상규명 최종 구현 기준 화면 설계서·ERD·아키텍처 명세

작성일: 2026-12-23 (KST) · 관련 이슈: #88  
기준 코드: `main` (Flyway V15, PR #94 디자인 전면 개편 · #92 부하 측정 · #96 일일 상한 반영) 및 최종 릴리스 PR #90(운영 리허설·응답 헤더), #91(해시 라우팅·활성 작업 복구), #93(채팅 분할 조회·근거 보강·전송 보호)

> **문서 경계**  
> 이 문서는 팀의 기존 확정 기획([기획 목차](planning/README.md)) 및 디자인 시안([화면 명세](design/SCREEN-SPEC.md)) 원본을 변경하지 않고, **최종 구현 코드와 실제 스키마(V1~V15) 기준으로 화면·ERD·아키텍처·검증 현황을 대조 정리**한 기준서입니다.

---

## 1. 화면 설계서 (최종 구현 기준)

### 1.1 내비게이션·라우팅 구조

| 경로 / 해시 / 쿼리 | 대상 화면 | 인증 필요 | 구현 기준 동작 및 예외 처리 |
| --- | --- | --- | --- |
| `?view=health` | 진단 화면 (`HealthStatus.vue`) | 불필요 | `/api/v1/health` 조회로 API·DB 연결 상태만 표시(로그인/해시 복원 생략) |
| `#reset=<token>` | 비밀번호 재설정 완료 (`PasswordReset.vue`) | 불필요 | 진입 직후 `history.replaceState`로 해시에서 토큰 제거(브라우저 이력·리퍼러 노출 방지) |
| (미로그인 기본) | 로그인·회원가입 (`App.vue`) | 불필요 | 이메일 로그인·가입, 비밀번호 재설정 진입, 활성화된 Google·Kakao·Naver 소셜 로그인 |
| `#record` (기본 로그인 탭) | 녹음·파일 선택 홈 (`VoiceCapture.vue`) | 필요 | 직접 녹음(최대 10분) 또는 기기 파일 선택(최대 25MiB), 저음량/무음 감지, 미리 듣기, 외부 STT 동의 |
| `#history` | 내 기록 목록 (`RecordFlow.vue`) | 필요 | 날짜(시작/종료일 UTC 경계)·상태·최종 판정 필터, 커서 페이징(`더 보기`), 활성 작업 상태 표시(PR #91) |
| `#history/:id` | 기록 상세 (`RecordFlow.vue`) | 필요 | 양의 안전 정수(`1..MAX_SAFE_INTEGER`)만 상세 복원, 잘못된 ID는 `#record`로 대체(PR #91) |
| `#account` | 계정 관리 (`App.vue` 슬롯) | 필요 | 비밀번호 변경, 소셜 계정 연결, 로그아웃, 회원 탈퇴 모달(`WithdrawAccount.vue`) |

**이탈·동시 조작 보호 규칙**
- `active`(녹음·파일 검사 중), `waiting`(전송·검토 저장·삭제 요청 중), `chatBusy`(추가 질문 응답 대기 중, PR #93)에는 상단 탭 이동 및 삭제 버튼을 비활성화합니다.
- 대본 검토 수정(`draft && touched`, PR #91) 또는 보완 편집(`supplementing`) 중 화면 이동·로그아웃 시 확인 대화상자를 띄우며, `beforeunload` 경고로 의도치 않은 새로고침·닫기를 방지합니다(PR #91).
- 로그아웃·세션 만료(`returnToLogin`) 시 `#history*`, `#account` 해시를 `#record`로 초기화해 다른 계정이 이전 주소를 열지 않도록 차단합니다(PR #91).

### 1.2 공통 컴포넌트 및 프론트엔드 모듈 구성

| 구분 | 파일 | 역할 |
| --- | --- | --- |
| 앱 셸·계정 | `frontend/src/App.vue` | 세션 복원, 로그인/가입/소셜/비밀번호 변경/계정 슬롯 조합 |
| 공통 입력 | `frontend/src/PasswordField.vue` | 비밀번호 표시 토글, `revision` 변경 시 자동 숨김, ARIA 오류 연결 |
| 공통 계정 흐름 | `frontend/src/PasswordReset.vue` | 재설정 링크 요청 및 토큰 기반 새 비밀번호 저장 |
| 공통 탈퇴 모달 | `frontend/src/WithdrawAccount.vue` | `<dialog>` 기반 삭제 범위 고지, `'회원 탈퇴'` 문구·비밀번호/5분 재인증 확인 |
| 진단 컴포넌트 | `frontend/src/HealthStatus.vue` | API·DB 헬스 진단 UI |
| 기록 통합 셸 | `frontend/src/records/RecordFlow.vue` | PC 좌측 사이드바 + 모바일 하단 3탭바·상단 미니바, 해시 라우팅, 필터·목록·PC 2단 상세·오디오 재생/다운로드·삭제·폴링 제어 |
| 녹음·업로드 | `frontend/src/records/VoiceCapture.vue` | 마이크 녹음(Wake Lock, 10분 제한, 저음량/무음 모니터), 파일 업로드(영상 트랙 차단), 동의 |
| 대본 검토 | `frontend/src/records/TranscriptReview.vue` | 최초 검토(`initial`) 및 보완(`supplement`) 공용, 화자 역할 지정, 선택/일괄 가림·되돌리기, 분할/병합/삭제·복원, 동시 발화 분리, 개인정보 후보 탐지 |
| 분석 결과 | `frontend/src/records/AnalysisResult.vue` | 양측 등급·최종 판정·행동 별명(심각/위협 시 안전 모드로 양측 숨김)·근거·위로·조언·유보 안내 |
| 결과 후속 도구 | `frontend/src/records/ResultActions.vue` | 대응 예시 문장 복사, 판정 근거 발언 원음 구간 재생 |
| 추가 질문 | `frontend/src/records/RecordChat.vue` | 완료 기록 전용 대화 펼침, 20건 커서 페이징(`이전 대화 보기`), 개인정보 후보 탐지/가림, 전송 중 보호(PR #93) |
| 검증 패널 | `frontend/src/records/MeasurementPanel.vue` | `?qa=1` + HTTPS 환경 전용 실측 기록, 다운로드 파일 바이트 대조, 정답 TXT 문자오류율(CER) 대조, JSON 내보내기 |
| 핵심 순수 모듈 | `api.js`, `router.js`(PR #91), `jobs.js`, `capture.js`, `level.js`, `review.js`, `privacy.js`, `evidence.js`, `nicknames.js`, `measurement.js`, `reference.js`, `auth.js`, `social.js`, `rememberedEmail.js`, `health.js` | 브라우저 DOM과 분리된 검증 가능한 상태·파싱·API 클라이언트(Node 단위 테스트 60건 대상) |

### 1.3 핵심 화면 상태별 흐름

1. **녹음 및 파일 선택 (`VoiceCapture.vue`)**: `idle` → `recording`(무음/저음량 경고, 10분 자동 종료) 또는 `checking`(메타데이터·Ogg 영상 트랙 차단) → `consent`(미리 듣기, 기기 저장, 폐기, 동의 후 전송) → `sending`(동일 `Idempotency-Key` 재시도).
2. **전사·분석 작업 대기 및 복구 (`RecordFlow.vue` + `jobs.js` + `router.js`)**:
   - `POST /api/v1/records/{id}/jobs` 접수 후 영수증(`jobId`) 폴링.
   - 재접속·새로고침 시 `GET /api/v1/records/jobs/active`로 본인 활성 작업(`QUEUED`/`RUNNING`)을 복원해 목록과 상세 모두에 `전사 대기 중` / `전사 진행 중` / `분석 대기 중` / `분석 진행 중`을 표시하며, 추적 중인 작업이 종료되면 `/jobs/{jobId}`에서 실패 코드까지 확인합니다(PR #91).
3. **대본 검토 및 보완 (`TranscriptReview.vue`)**:
   - 최초 검토(`PENDING_REVIEW`): 직원·본인 화자 지정, 개인정보 후보 일괄/선택 가림, 발언 분할·병합·삭제·복원, 겹침 구간 분리 후 `PUT /api/v1/records/{id}/transcript/review` 확정.
   - 판단 유보(`NEEDS_INFO`): 남은 보완 횟수(최대 2회) 표시, 변경 여부 검증 후 `POST /api/v1/records/{id}/supplements`로 v2~v3 생성 및 재분석.
4. **분석 결과·근거·추가 질문 (`AnalysisResult.vue` + `ResultActions.vue` + `RecordChat.vue`)**:
   - 완료(`COMPLETED`): 양측 등급·판정 요약·근거 원음 구간 재생·대응 문장 복사·추가 질문(최근 20건 + `이전 대화 보기`, 삭제 확인 시 차단).
   - 삭제 확인: `녹음만 삭제`(검토 완료 + 원본 존재 시), `기록 전체 삭제`(대본·결과·대화 포함).

### 1.4 기존 기획·디자인 문서 대비 최종 구현 차이 대조표

| 항목 | 기존 기획/디자인 문서 | 최종 구현 상태 | 비고 |
| --- | --- | --- | --- |
| 추가 질문 API 경로 | `docs/planning/interfaces.md`: `/records/{id}/messages` 검토안 | `/api/v1/records/{id}/chat` (`GET ?before=`, `POST`) | PR #58, #93 확정 구현 |
| 비동기 작업 접수·조회 | 검토안: `POST /stt`, `POST /analyses` 202 응답 가정 | 동기 `/stt`·`/analyses` 유지 + 비동기 `POST /jobs`, `GET /jobs/{key}`, `GET /jobs/active`(PR #91) 병행 | `RecordCapacity` 전역 3/회원 2 한도 공유(#78) |
| 비밀번호 재설정 테이블 | V2 `password_reset_token` 생성 | 실제 런타임은 V4 `password_reset`(회원당 1행 덮어쓰기) 사용 | V2 테이블은 스키마 호환성 유지를 위해 보존 |
| 프론트엔드 라우팅 | `docs/design/SCREEN-SPEC.md`: 3탭 구조 정의(라우터 방식 미지정) | 해시 라우팅(`#record`, `#history`, `#history/:id`, `#account`) | 정적 SPA 단일 진입점(`/`)과 호환(PR #91) |
| 디자인 시스템·UI 스택 | `docs/design/DESIGN.md`, `SCREEN-SPEC.md` (이슈 #40·#41) | PR #94(`c9892f5`)로 Tailwind CSS v4, `lucide-vue-next`, Pretendard 웹폰트 CDN, 모바일 하단 3탭바·PC 좌측 사이드바·상세 2단 확장·안전 모드 오라·버블형 채팅 UI 전면 반영 완료 | 운영 CSP(`ProductionHeaders`, PR #90)에서 인라인 스타일 및 `https://cdn.jsdelivr.net` 허용으로 정합화 |

---

## 2. 최종 ERD (MySQL 8.4 · Flyway V1~V15 기준)

### 2.1 엔티티 관계도 (ER Diagram)

```mermaid
erDiagram
    app_user ||--o{ social_identity : "links (CASCADE)"
    app_user ||--o| password_reset : "active reset (CASCADE)"
    app_user ||--o{ password_reset_token : "legacy schema (RESTRICT)"
    app_user ||--o{ retired_upload_key : "retires deleted keys (CASCADE)"
    app_user ||--o{ analysis_session : "owns (RESTRICT)"

    analysis_session ||--o| audio_asset : "has original (RESTRICT)"
    analysis_session ||--o{ transcript_revision : "versions v1..v3 (RESTRICT)"
    analysis_session ||--o{ analysis_result : "attempts 1..3 (RESTRICT)"
    analysis_session ||--o{ record_job : "async jobs (CASCADE)"

    audio_asset ||--o| recorded_audio_blob : "consent & bytes/sha256 (CASCADE)"
    audio_asset ||--o| private_audio_object : "S3 object tracking (SET NULL)"

    transcript_revision ||--o{ utterance : "ordered turns (RESTRICT)"
    transcript_revision ||--o{ analysis_result : "evaluated by (RESTRICT)"

    analysis_result ||--o{ analysis_evidence : "cites (RESTRICT)"
    utterance ||--o{ analysis_evidence : "cited as evidence (RESTRICT)"
    analysis_result ||--o{ chat_message : "follow-up chat (RESTRICT)"

    app_user {
        BIGINT id PK
        VARCHAR email UK "NULL 허용(V5 소셜 전용)"
        VARCHAR password_hash
        VARCHAR status "ACTIVE|DELETING"
        DATETIME created_at
        DATETIME updated_at
    }
    social_identity {
        BIGINT id PK
        BIGINT member_id FK
        VARCHAR provider "UK(provider,subject) UK(member_id,provider)"
        VARCHAR subject
    }
    password_reset {
        BIGINT member_id PK,FK
        VARCHAR token_digest UK
        VARCHAR password_version
        BIGINT issued_at_ms
        BIGINT expires_at_ms
    }
    analysis_session {
        BIGINT id PK "API recordId"
        BIGINT owner_id FK
        VARCHAR upload_request_key "UK(owner_id,upload_request_key)"
        CHAR upload_fingerprint
        VARCHAR status "11종 상태(V6)"
        INT current_version
        DATETIME recorded_at
        DATETIME saved_at
        VARCHAR error_code
        CHAR job_token "리스 토큰(V8)"
        DATETIME job_deadline "리스 만료(V8)"
    }
    audio_asset {
        BIGINT id PK
        BIGINT session_id FK,UK
        VARCHAR storage_key UK
        VARCHAR mime_type
        BIGINT size_bytes
        INT duration_ms
        VARCHAR status "STAGED|ACTIVE|DELETING"
    }
    recorded_audio_blob {
        BIGINT audio_asset_id PK,FK
        LONGBLOB source_bytes "DB 모드 NULL 불가, S3 모드 NULL(V14)"
        CHAR object_sha256 "S3 모드 SHA-256(V14 XOR 제약)"
        DATETIME stt_consent_at
    }
    private_audio_object {
        VARCHAR object_key PK "UUID (S3 key=audio/uuid)"
        VARCHAR bucket
        BIGINT asset_id FK,UK "삭제 시 SET NULL"
        BINARY reservation UK
        DATETIME retry_at
        INT attempts
    }
    transcript_revision {
        BIGINT id PK
        BIGINT session_id FK
        INT version_no "UK(session_id,version_no)"
        VARCHAR user_speaker "A|B|NULL"
        VARCHAR employee_speaker "A|B|NULL"
        TEXT context_redacted
        VARCHAR mask_state "PENDING|AUTO|REVIEWED"
        DATETIME confirmed_at
        INT base_version "보완 기준 버전(V9)"
        VARCHAR request_key "보완 멱등 키(V9)"
        CHAR request_fingerprint "V9"
        VARCHAR rule_version "고정 판단 규칙 버전(V12)"
    }
    utterance {
        BIGINT id PK
        BIGINT revision_id FK
        INT seq_no "UK(revision_id,seq_no)"
        VARCHAR speaker "A|B|UNKNOWN"
        TEXT redacted_text
        VARCHAR origin "STT|AUDIO_AI|CORRECTED|MANUAL"
        VARCHAR review_status "UNREVIEWED|CONFIRMED|UNCERTAIN"
        VARCHAR mask_mode "NONE|AUTO|MANUAL|ADJUSTED"
        INT start_ms
        INT end_ms
        DECIMAL confidence
    }
    analysis_result {
        BIGINT id PK
        BIGINT session_id FK
        BIGINT revision_id FK
        TINYINT attempt_no "1..3 UK(session_id,attempt_no)"
        VARCHAR status "QUEUED|RUNNING|SUCCEEDED|FAILED"
        VARCHAR disposition "FINAL|DEFERRED|NULL"
        BIGINT final_session_id UK "STORED 생성열: FINAL당 1건 보장"
        VARCHAR employee_level "NONE|MILD|CAUTION|SEVERE"
        VARCHAR customer_level "NONE|MILD|CAUTION|SEVERE"
        VARCHAR verdict "NEITHER|EMPLOYEE|CUSTOMER|BOTH"
        JSON assessments_json
        JSON response_json
        JSON missing_context_json
    }
    analysis_evidence {
        BIGINT id PK
        BIGINT result_id FK
        BIGINT utterance_id FK
        BIGINT revision_id FK
        VARCHAR assessment_key
    }
    chat_message {
        BIGINT id PK
        BIGINT result_id FK
        INT seq_no "UK(result_id,seq_no)"
        VARCHAR turn_key "UK(result_id,turn_key,role)"
        VARCHAR role "USER|ASSISTANT"
        TEXT content
        VARCHAR status "PENDING|SUCCEEDED|FAILED"
    }
    record_job {
        CHAR job_id PK "UUID"
        BIGINT session_id FK
        INT requested_version "0=STT, >=1=ANALYSIS"
        ENUM state "QUEUED|RUNNING|DONE|FAILED"
        VARCHAR error_code
        DATETIME created_at
        DATETIME changed_at
    }
```

> **독립 운영/제어 테이블 3개 (FK 없음)**
> - `app_health_probe` (V1): DB 연결 및 `utf8mb4` 왕복 진단용 고정 1행(`id=1`).
> - `external_cleanup` (V11·V13): 회원 탈퇴·기록 삭제와 독립적으로 AssemblyAI 외부 전사 삭제를 재시도(`due_ms IS NULL`이면 수동 확인 대상).
> - `record_job_gate` (V15): 비동기 작업 큐 접수 시 전역 15건·회원당 2건 한도를 직렬화하는 단일 행 잠금 게이트(`id=1`).

### 2.2 Flyway 마이그레이션 이력 (V1 ~ V15)

| 버전 | 파일명 | 핵심 변경 |
| --- | --- | --- |
| V1 | `db/migration/V1__create_health_probe.sql` | `app_health_probe` 진단 테이블 (H2·MySQL 공통) |
| V2 | `db/mysql/V2__create_planning_schema.sql` | 도메인 9개 테이블(`app_user`~`password_reset_token`), CHECK/FK 제약 |
| V3 | `db/mysql/V3__add_social_identities.sql` | `social_identity` 소셜 로그인·연결 테이블 |
| V4 | `db/mysql/V4__add_password_reset.sql` | `password_reset` 회원당 단일 재설정 토큰 해시 테이블 |
| V5 | `db/mysql/V5__allow_social_only_members.sql` | `app_user.email` NULL 허용(소셜 전용 회원 지원) |
| V6 | `db/mysql/V6__add_stt_review_states.sql` | `analysis_session.status`에 `TRANSCRIBING`, `PENDING_REVIEW` 추가 |
| V7 | `db/mysql/V7__private_recordings.sql` | `recorded_audio_blob` 동의 시각(`stt_consent_at`) 및 25MiB 크기 제약 |
| V8 | `db/mysql/V8__record_job_lease.sql` | `analysis_session.job_token`, `job_deadline` 리스 쌍 제약 |
| V9 | `db/mysql/V9__supplement_idempotency.sql` | `transcript_revision` 보완 기준 버전·멱등 키·지문 제약 |
| V10 | `db/mysql/V10__retired_upload_key.sql` | `retired_upload_key` 전체 삭제된 업로드 키의 지연 재전송 차단 |
| V11 | `db/mysql/V11__external_cleanup.sql` | `external_cleanup` 외부 STT 삭제 재시도 큐 |
| V12 | `db/mysql/V12__transcript_rule_version.sql` | `transcript_revision.rule_version` 판단 규칙 버전 고정 |
| V13 | `db/mysql/V13__external_cleanup_binary_ids.sql` | `external_cleanup` 식별자 열 `ascii_bin` 대소문자 구분 정렬 |
| V14 | `db/mysql/V14__private_audio_objects.sql` | `recorded_audio_blob` DB/S3 XOR 제약 + `private_audio_object` 지연 삭제 추적 |
| V15 | `db/mysql/V15__record_jobs.sql` | `record_job_gate` + `record_job` 비동기 전사·분석 접수/복구 |

---

## 3. 최종 시스템 아키텍처

### 3.1 런타임 컴포넌트 및 요청 경계

```mermaid
flowchart TD
    Browser["브라우저 SPA (Vue 3 · Vite 정적 번들)"]
    subgraph Filters["Spring Servlet 필터 체인"]
        PH["ProductionHeaders (prod HTTPS 보안 헤더 · PR #90)"]
        TF["TransportFilter (비로컬 HTTP 403 차단)"]
        RL["RequestLimits (IP/회원 분당·동시 + UTC 일일 상한 · PR #96)"]
    end
    subgraph WebAPI["REST 컨트롤러 계층 (/api/v1)"]
        AuthC["Auth · Social · PasswordReset · Withdrawal"]
        RecC["RecordingController · RecordDetailController"]
        TrC["TranscriptController · AnalysisController"]
        JobC["RecordJobs · ActiveRecordJobs (PR #91) · RecordChat (PR #93)"]
    end
    Cap["RecordCapacity Interceptor (전역 동시 3 · 회원 2)"]
    Sched["RecordScheduling (taskScheduler 2 / cleanupScheduler 2)"]
    subgraph Data["데이터 접근 경계"]
        JPA["Spring Data JPA (회원·세션·대본·발언 엔티티)"]
        MyBatis["MyBatis (HistoryReadMapper 동적 필터·커서 목록)"]
        JDBC["JdbcTemplate (오디오 청크·작업 큐·채팅·삭제 트랜잭션)"]
    end
    DB[("MySQL 8.4 (local:3307 / prod TLS VERIFY_IDENTITY)")]
    S3[("비공개 S3 버킷 (prod: audio/{uuid}, AES256, SHA-256 검증)")]
    STT["AssemblyAI STT 3.7 (전사 + 외부 삭제)"]
    LLM["OpenAI 호환 LLM (Spring AI Tool Calling 판정 + 추가 질문)"]

    Browser -->|HTTPS 443/8443| PH --> TF --> RL --> WebAPI
    TrC --> Cap
    JobC --> Cap
    WebAPI --> Data
    Sched --> JobC
    Sched --> S3
    Sched --> STT
    Data --> DB
    RecC --> S3
    TrC --> STT
    TrC --> LLM
    JobC --> LLM
```

### 3.2 핵심 비동기 전사·판정·대화 흐름

```mermaid
sequenceDiagram
    participant U as 브라우저 SPA
    participant API as Spring Boot API
    participant DB as MySQL 8.4
    participant S3 as 비공개 S3 (prod)
    participant AI as AssemblyAI / LLM

    U->>API: POST /api/v1/records (원본 + sttConsent=true + Idempotency-Key)
    API->>API: AudioCheck (FFmpeg/FFprobe 길이·음성 트랙 검증)
    API->>DB: private_audio_object 예약 (prod)
    API->>S3: PutObject (ifNoneMatch=*, AES256, SHA-256)
    API->>DB: analysis_session(STORED) + audio_asset + recorded_audio_blob 저장
    API-->>U: 201 Created (recordId)

    U->>API: POST /api/v1/records/{id}/jobs (phase=STT)
    API->>DB: record_job_gate 잠금 → record_job(QUEUED) 저장
    API-->>U: 202 Accepted (jobId)
    Note over API,DB: RecordJobs.dispatch()가 RecordCapacity(전역 3/회원 2) 획득 후 실행
    API->>AI: AssemblyAI 전사 요청 → 결과 수신 후 외부 전사 삭제(미확인 시 external_cleanup)
    API->>DB: transcript_revision(v1) + utterance 저장, status=PENDING_REVIEW, job=DONE

    U->>API: PUT /api/v1/records/{id}/transcript/review (화자·가림 확정)
    U->>API: POST /api/v1/records/{id}/jobs (phase=ANALYSIS, versionNo=1)
    API->>AI: Spring AI Tool Calling (getJudgmentRules -> rules-v1.json) 판정
    API->>DB: 서버 검증 후 analysis_result(FINAL/DEFERRED) + analysis_evidence 저장

    U->>API: GET/POST /api/v1/records/{id}/chat (?before= 커서 20건, 최근 10건+확정 근거 전달)
    API->>DB: 마지막 seq_no 경합 검증 후 USER/ASSISTANT 1쌍 원자 저장
```

### 3.3 최종 REST API 엔드포인트 일람

| 도메인 | 메서드 및 경로 | 역할 |
| --- | --- | --- |
| 진단 | `GET /api/v1/health` | API 및 MySQL `app_health_probe` 상태 반환 |
| 계정·인증 | `POST /api/v1/members`, `POST /api/v1/sessions`, `GET /api/v1/sessions/current`, `PATCH /api/v1/members/me/password`, `DELETE /api/v1/sessions/current` | 회원가입·로그인·세션 복원·비밀번호 변경·로그아웃 |
| 소셜 인증 | `GET /api/v1/social/providers`, `GET /api/v1/social/result`, `POST /api/v1/social/{provider}/start` | 소셜 설정 상태 조회, 콜백 결과 조회, 로그인/연결 시작 |
| 비밀번호 재설정 | `POST /api/v1/password-resets`, `POST /api/v1/password-resets/complete` | 비동기 메일 큐 접수, 일회용 토큰 검증 및 재설정 |
| 회원 탈퇴 | `DELETE /api/v1/members/me` | 본인 잠금 후 계정·소셜·원본·대본·판정·대화 일괄 트랜잭션 삭제 |
| 기록·원본 | `POST /api/v1/records`, `GET /api/v1/records`, `GET /api/v1/records/{id}`, `GET /api/v1/records/{id}/audio`, `DELETE /api/v1/records/{id}/audio`, `DELETE /api/v1/records/{id}` | 업로드, 필터 목록, 상세, Range 재생/첨부 다운로드, 원본만/전체 삭제 |
| 대본·보완 | `POST /api/v1/records/{id}/stt`, `GET /api/v1/records/{id}/transcript`, `PUT /api/v1/records/{id}/roles`, `PUT /api/v1/records/{id}/transcript/review`, `POST /api/v1/records/{id}/supplements` | 동기 STT, 미검토 대본 조회, 역할 지정, 최초 검토 확정, 보완 v2~v3 생성 |
| 분석·비동기 작업 | `POST /api/v1/records/{id}/analyses`, `POST /api/v1/records/{id}/jobs`, `GET /api/v1/records/{id}/jobs/{key}`, `GET /api/v1/records/jobs/active` (PR #91) | 동기 분석, 비동기 STT/분석 접수, 영수증 조회, 본인 활성 작업 조회 |
| 추가 질문 | `GET /api/v1/records/{id}/chat?before=`, `POST /api/v1/records/{id}/chat` (PR #93) | 20건 커서 페이징 조회, 확정 근거 기반 후속 답변 생성·저장 |

### 3.4 로컬 개발 vs 운영 배포 설정 분리

| 항목 | 로컬 (`local`, `LocalDatabaseSafety`) | 운영 (`prod`, `ProductionSafety`) |
| --- | --- | --- |
| 진입 인수 | 기본 실행(`local` 프로필만 허용) | `--spring.profiles.active=prod` 단일 인수 필수 |
| DB 접속 | `127.0.0.1:3307/jinsang_dev` (`jinsang_app`, `compose.yaml`) | `jdbc:mysql://${JG_DB_HOST}:3306/jinsang_prod?sslMode=VERIFY_IDENTITY&...` (`jinsang_service`) |
| 비밀값 주입 | 루트 `.env` (`application-local.yml` 전용 import) | `configtree:/run/secrets/` (`db-password`, `stt-key`, `analysis-key` 파일 마운트) |
| 전송·쿠키·헤더 | 로컬 루프백 HTTP 허용, 사설 IP는 HTTPS(`scripts/phone.mjs`) | TLS 1.2/1.3 필수(`8443`), `Secure` 쿠키, `ProductionHeaders`(HSTS·CSP[`'self'` + 인라인 스타일 + Pretendard `cdn.jsdelivr.net`]·Permissions-Policy·X-Frame-Options, PR #90) |
| 원본 저장소 | 기본 DB `LONGBLOB` 청크 스트리밍 | 비공개 S3(`JG_AUDIO_BUCKET`, AES256, SHA-256 무결성 검증, 지연 삭제 재시도) |
| 요청·음성 보호 | 개발 기본 비활성(테스트/설정으로 선택 활성) | `jg.limits.enabled=true`(분당·동시 + UTC 일일 상한 PR #96), `jg.audio.verify=true`(FFmpeg/FFprobe) 강제 |
| 컨테이너 격리 | 로컬 Docker Compose DB만 사용 | `deploy/Dockerfile`(non-root `10001`), `deploy/compose.yaml`(`read_only`, `tmpfs /tmp`, `cap_drop: [ALL]`, `mem_limit: 2g`, `pids_limit: 256`) |
| 스케일링 경계 | 단일 프로세스 | 단일 JVM 기준(`RequestLimits`, `RecordCapacity`, `RecordChat.active`). 다중 서버 확장 시 공유 스토어/분산 락 전환 필요 |

---

## 4. 검증 현황과 운영 전환 전 잔여 확인 사항

### 4.1 자동 검증 완료 항목

| 검증 영역 | 근거 및 측정치 |
| --- | --- |
| 백엔드 단위·H2 통합 | `./mvnw -B clean verify` (200+ 테스트 통과, `ProductionSafetyTest`, `ProductionHeadersTest`, `ActiveRecordJobsTest`, `RecordChatPersistenceTest`, `RequestLimitsTest` 포함) |
| 격리 MySQL 8.4 통합 + 모바일 HTTPS 브라우저 | CI `MySQL 8.4 integration (isolated)` 통과 (`HistorySearchMySqlTest`, `AuthMySqlTest`, `RecordDetailMySqlTest`, `TranscriptMySqlTest`, `RecordingMySqlTest`, `RecordJobLeaseMySqlTest`, `MobileFlowMySqlTest`) |
| 대기열 포화 및 재접속 복구 (PR #91) | 작업 15건 포화 후 16번째 503 차단, 타 회원 차단, 반복 `/jobs/active` 조회 및 원래 `jobId` 완료 확인 |
| 25MiB 대용량 동시 부하 (PR #92) | 별도 계정 3건 동시 전사 + 25MiB 다운로드 3회 + 1MiB 구간 재생 24회 + DB 조회 100회: `initialMiB=729`, `peakMiB=867`, `db100P95=3.21ms`, `range24P95=44.16ms`, `download3Max=577.24ms` |
| 채팅 분할 조회·근거·경합 (PR #93) | 42개 메시지 20건 경계 페이징, 오래된 `turnKey` 재시도, `seq_no` 경합 409, 유도 질문 로컬 안내 및 판정 불변 확인 |
| 운영 이미지·HTTPS·S3·백업 복원 리허설 (PR #90) | `deploy/test_monitor.py`(3/3 통과) + `deploy/rehearse.sh`: 실제 Docker 이미지, TLS, 보안 헤더, Flyway V15, 로그인, FFmpeg, Moto S3 익명 403/서명 200/지연 삭제 404, `mysqldump` 별도 스키마 복원(`restoreMs=362ms`) 및 `deploy/audit.sql` 전체 0건 검증 통과 |
| 프론트엔드 단위·빌드 | `npm test` (60건 통과) + `npm run build` 통과 |

### 4.2 실환경·실기기 검증이 남은 항목 (미검증)

1. **실사용 AI 정확도 및 실기기 마이크 실측**: 저장소에는 실제 AssemblyAI + 실제 판정 모델로 4종 대화 시나리오(환불 응대·상품 교환·음식점·카페 대기)를 측정한 실측 결과와 Windows Chrome / iPhone Safari / Android Chrome 실제 마이크 1분·10분 녹음 자료가 아직 없습니다. 시연 전 `https://<host>?qa=1`의 `MeasurementPanel`과 `docs/mobile-recording.md` 절차로 실측이 필요합니다.
2. **실제 운영 인프라 검증**: 실제 공개 DNS, 공개 CA TLS 인증서, 관리형 외부 MySQL(`jinsang_prod`), AWS S3 비공개 버킷 IAM(`audio/` 최소 권한)·물리 삭제·버전 관리 비활성화, 외부 감시 서버에서 `deploy/monitor.py`와 `deploy/audit.sql` 기반 담당자 알림 수신 및 실제 백업 시점 복구 시간 측정은 운영 환경 준비 후 수행해야 합니다.
3. **다중 서버 수평 확장 제어**: 현재 `RequestLimits`·`RecordCapacity`·`RecordChat.active`는 단일 JVM 프로세스 범위입니다. 복수 인스턴스 배포 전에는 공유 저장소 기반 제어로 전환이 필요합니다.
