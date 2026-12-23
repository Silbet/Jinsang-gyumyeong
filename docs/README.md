# 진상규명 문서 인덱스

**FR 번호를 알면 [기획 목차](planning/README.md)에서 해당 ID를 찾는다.** 작업명으로 찾을 때는 아래 표에서 필요한 항목을 바로 연다. 기능별 링크는 해당 범위의 첫 명세로 이동한다.

## 기능과 정책

| 작업 | 기능 명세 | 함께 확인할 기준 |
| --- | --- | --- |
| 회원가입·로그인·탈퇴·비밀번호 | [FR-001~006](planning/account-recording.md#fr-001) | [로컬 인증 구현](auth-local.md) · [비밀번호 보호](planning/quality.md#nfr-001) |
| 녹음 시작·상태·취소 | [FR-007~009](planning/account-recording.md#fr-007) | [모바일 호환](planning/quality.md#nfr-005) |
| 녹음 종료·외부 STT 동의·수동 가림·재시도 | [FR-010~011](planning/account-recording.md#fr-010) | [D-001 외부 STT 동의·가림](planning/decisions.md#d-001) · [중복 방지](planning/quality.md#nfr-006) |
| STT·화자 구분·대본 생성 | [FR-012~014](planning/analysis.md#fr-012) | [D-001 외부 STT 동의·가림](planning/decisions.md#d-001) · [D-003 외부 모델](planning/decisions.md#d-003) · [비교 실험](planning/stt-selection.md) |
| 분석 요청·진행 상태 | [FR-015~016](planning/analysis.md#fr-015) | [처리 성능](planning/quality.md#nfr-008) |
| 양측 판별·심각도·유형·판단 유보 | [FR-017~020](planning/analysis.md#fr-017) | [판정 규칙](planning/analysis.md#판정-규칙) · [판단 신뢰성](planning/quality.md#nfr-009) · [검토 자료](planning/README.md#프로젝트와-검토-자료) |
| 대본 확인·수정·상황 추가·재분석 | [FR-021~024](planning/analysis.md#fr-021) | [D-001 최초 검토와 보완](planning/decisions.md#d-001) |
| 판정 요약·위로·근거·대응 조언 | [FR-025~028](planning/analysis.md#fr-025) | [D-002 별명 표기 상태](planning/decisions.md#d-002) · [별명 사전](planning/behavior-nicknames.md) |
| 결과 저장·기록 목록·상세·삭제 | [FR-029~032](planning/history-chat.md#fr-029) | [접근 제어](planning/quality.md#nfr-003) · [삭제 범위](planning/quality.md#nfr-007) · [로컬 기록 상세 API](record-detail-local.md) · [모바일 녹음부터 결과까지](mobile-recording.md) |
| 원본 보관·재생·다운로드·삭제 | [FR-033~036](planning/history-chat.md#fr-033) | [원본 무결성](planning/quality.md#nfr-004) · [삭제 범위](planning/quality.md#nfr-007) |
| 추가 질문·맥락·대화 저장·이어가기 | [FR-037~040](planning/history-chat.md#fr-037) | [접근 제어](planning/quality.md#nfr-003) |

확정 명세와 결정이 기능 기준이다. [비기능 요구사항](planning/quality.md)은 검증 목표이며, [미결정 사항](planning/decisions.md#open-questions)과 [보류 아이디어](planning/decisions.md#ideas)는 구현 범위로 가정하지 않는다.

## 개발과 협업

| 작업 | 바로가기 |
| --- | --- |
| 휴대폰 HTTPS 녹음·분석 검증 | [시작 방법, 연동 설정과 기기 검증](mobile-recording.md) · [외부 전사 정리](mobile-recording.md#cleanup) · [실측 기록](mobile-recording.md#device-qa) · [서버 재시작 이후 작업 복구](recording-job-recovery.md) |
| 환경 구성·실행·테스트 | [실행 안내](../README.md) · [JPA와 MyBatis](../README.md#jpa--mybatis의-경계) · [문제 해결](../README.md#문제가-생기면) |
| Railway 발표용 배포 준비 | [무료 체험 확인과 시연 설정](../deploy/README.md#railway-demo) |
| 인증 설정·DB 확인 | [소셜 로그인](auth-local.md#optional-social-sign-in) · [비밀번호 재설정](auth-local.md#optional-password-reset-delivery) · [DB 검토](auth-local.md#database-and-review) |
| 프로젝트 범위·설계 배경 | [MVP와 시나리오](planning/overview.md) · [API·데이터 검토안](planning/interfaces.md) · [회의 기록](planning/meeting-decisions.md) |
| 프론트엔드 디자인·UX·검수 | [디자인 시스템](design/DESIGN.md) · [UX Writing](design/UX-WRITING.md) · [화면별 시각·상태 명세](design/SCREEN-SPEC.md) · [검수 체크리스트](design/REVIEW-CHECKLIST.md) |
| 이슈·PR·리뷰 | [협업 규칙](../AGENTS.md) · [이슈 양식](../.github/ISSUE_TEMPLATE/) · [PR 양식](../.github/pull_request_template.md) |

<a id="index-maintenance"></a>
## 목차 관리

- 기능 ID와 세부 명세 링크는 [기획 목차](planning/README.md#작성-방법)에서 관리한다. 기능 범위가 달라지면 위 표의 범위와 시작 링크도 조정한다.
- 새 기획 근거는 [프로젝트와 검토 자료](planning/README.md#프로젝트와-검토-자료)에 연결한다. 새 작업 분야나 자주 쓰는 진입점은 이 인덱스에 추가한다.
- 문서를 이동하거나 삭제할 때는 기존 링크를 같은 변경에서 수정한다. 상대 경로와 대상 문서의 제목 또는 고정 앵커가 일치하는지 확인한다.
