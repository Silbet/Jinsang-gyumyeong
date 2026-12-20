# 진상규명 기획 목차

음성 대화를 AI로 분석해 사용자의 대응을 돕는 프로젝트다. 이 페이지에서 기능별 최신 명세를 찾는다.

## 확정 명세

기존 팀 요구사항 기준이다. 확인은 구현 또는 테스트 완료를 의미하지 않는다. 비기능 검증 항목과 변경 이력은 아래 별도 링크에서 확인한다.

| 요구사항 ID | 기능 | 명세 링크 | 최종 수정일 |
| --- | --- | --- | --- |
| FR-001 | 회원가입 | [명세](account-recording.md#fr-001) | 2026-12-17 |
| FR-002 | 로그인 | [명세](account-recording.md#fr-002) | 2026-12-17 |
| FR-003 | 로그아웃 | [명세](account-recording.md#fr-003) | 2026-12-17 |
| FR-004 | 회원 탈퇴 | [명세](account-recording.md#fr-004) | 2026-12-17 |
| FR-005 | 비밀번호 변경 | [명세](account-recording.md#fr-005) | 2026-12-17 |
| FR-006 | 비밀번호 재설정 | [명세](account-recording.md#fr-006) | 2026-12-17 |
| FR-007 | 녹음 시작 | [명세](account-recording.md#fr-007) | 2026-12-17 |
| FR-008 | 상태 확인 | [명세](account-recording.md#fr-008) | 2026-12-17 |
| FR-009 | 녹음 취소 | [명세](account-recording.md#fr-009) | 2026-12-17 |
| FR-010 | 녹음 완료·외부 STT 동의 및 수동 가림 확인 | [명세](account-recording.md#fr-010) | 2026-12-21 |
| FR-011 | 전송 재시도 | [명세](account-recording.md#fr-011) | 2026-12-21 |
| FR-012 | 음성 처리 | [명세](analysis.md#fr-012) | 2026-12-21 |
| FR-013 | 화자와 역할 구분 | [명세](analysis.md#fr-013) | 2026-12-20 |
| FR-014 | 대본 생성 | [명세](analysis.md#fr-014) | 2026-12-21 |
| FR-015 | 분석 요청 | [명세](analysis.md#fr-015) | 2026-12-17 |
| FR-016 | 진행 상태 | [명세](analysis.md#fr-016) | 2026-12-17 |
| FR-017 | 양측 판별 | [명세](analysis.md#fr-017) | 2026-12-17 |
| FR-018 | 심각도 | [명세](analysis.md#fr-018) | 2026-12-17 |
| FR-019 | 유형 분류 | [명세](analysis.md#fr-019) | 2026-12-21 |
| FR-020 | 판단 유보 | [명세](analysis.md#fr-020) | 2026-12-17 |
| FR-021 | 대본 확인 | [명세](analysis.md#fr-021) | 2026-12-17 |
| FR-022 | 대본 수정 | [명세](analysis.md#fr-022) | 2026-12-17 |
| FR-023 | 상황 추가 | [명세](analysis.md#fr-023) | 2026-12-17 |
| FR-024 | 재분석 | [명세](analysis.md#fr-024) | 2026-12-17 |
| FR-025 | 판정 요약 | [명세](analysis.md#fr-025) | 2026-12-17 |
| FR-026 | 위로 | [명세](analysis.md#fr-026) | 2026-12-17 |
| FR-027 | 판단 근거 | [명세](analysis.md#fr-027) | 2026-12-17 |
| FR-028 | 대응 조언 | [명세](analysis.md#fr-028) | 2026-12-17 |
| FR-029 | 결과 저장 | [명세](history-chat.md#fr-029) | 2026-12-17 |
| FR-030 | 내 기록 목록 | [명세](history-chat.md#fr-030) | 2026-12-21 |
| FR-031 | 상세 조회 | [명세](history-chat.md#fr-031) | 2026-12-17 |
| FR-032 | 전체 기록 삭제 | [명세](history-chat.md#fr-032) | 2026-12-17 |
| FR-033 | 원본 보관 | [명세](history-chat.md#fr-033) | 2026-12-17 |
| FR-034 | 원본 재생 | [명세](history-chat.md#fr-034) | 2026-12-17 |
| FR-035 | 원본 다운로드 | [명세](history-chat.md#fr-035) | 2026-12-17 |
| FR-036 | 녹음만 삭제 | [명세](history-chat.md#fr-036) | 2026-12-21 |
| FR-037 | 추가 질문 | [명세](history-chat.md#fr-037) | 2026-12-17 |
| FR-038 | 맥락 기반 답변 | [명세](history-chat.md#fr-038) | 2026-12-17 |
| FR-039 | 대화 저장 | [명세](history-chat.md#fr-039) | 2026-12-17 |
| FR-040 | 대화 이어가기 | [명세](history-chat.md#fr-040) | 2026-12-17 |

## 프로젝트와 검토 자료

- [프로젝트 개요·MVP·사용자 시나리오](overview.md)
- [비기능 9건과 검증 조건](quality.md) · 원문 확인 표시 없음
- [외부 STT 전송 동의·수동 가림·검토 대기 확정 기록](decisions.md#d-001)
- [Spring AI Tool Calling 사용 결정](decisions.md#d-004) · [판단 기준 저장과 버전 관리](decisions.md#rule-storage)
- [외부 STT 선정 결정](decisions.md#d-003) · [한국어 4개 모델 비교와 검증 계획](stt-selection.md)
- [미결정·보류 아이디어](decisions.md) · [API·데이터 연동 검토안](interfaces.md) · [행동 별명 v2 사전](behavior-nicknames.md)
- [행동 유형별 근거와 AI 활용 전후 비교](judgment-evidence.md) · [D-4 검증](judgment-evidence.md#d4) · [D-5 프롬프트](judgment-evidence.md#d5) · [E 테스트와 결과](judgment-evidence.md#evaluation) · [8개 유형 규칙 JSON 초안](rules-v1.draft.json)
- [회의 결정 기록](meeting-decisions.md) · 참고용


## 작성 방법

- 기존 기획 문서가 있으면 해당 문서의 기능별 제목에 링크한다. 새 문서는 이 폴더에 Markdown으로 작성한다.
- 기능마다 고정 ID를 부여한다. 예를 들어 기능 요구사항은 `FR-001`, 비기능 요구사항은 `NFR-001`로 시작한다. 삭제한 ID는 재사용하지 않는다.
- 각 명세에 사용자와 목적, 정상 흐름, 예외 상황, 이번 범위에서 제외할 내용, 검증 가능한 완료 조건을 적는다.
- 초안과 회의 아이디어는 확정 목록에서 제외한다. 미결정 사항은 본문에서 별도로 표시한다.
- 변경 시 기존 명세와 이 표의 날짜를 함께 갱신한다. 변경 이유와 관련 이슈가 있으면 명세에 남긴다.

- GitHub ID는 바꾸지 않는다. 이전 Notion ID는 각 항목의 출처 ID로 남긴다. 확정 항목을 바꾸려면 검토안, 기능 본문과 목차 링크를 함께 갱신한다.
- 마지막 목차 갱신: 2026-12-21 (KST).
