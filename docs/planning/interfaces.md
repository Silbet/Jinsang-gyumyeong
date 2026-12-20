# 연동 계약과 데이터 설계

최종 수정일: 2026-12-21 (KST)  
**외부 STT 사전 동의, 전사 후 외부 즉시 삭제, 수동 가림 검토 후 분석 흐름은 확정([D-001](decisions.md#d-001), [D-003](decisions.md#d-003)), API·ERD의 세부 기술 규격은 연동 기준안.** HTTP 경로, 필드, 상태 문자열, 제품 이름이 모두 구현·배포됐다는 뜻은 아니다.

## 처리와 데이터 경계

1. 브라우저에서 녹음한다. 직접 종료·시간 만료 모두 기기에 임시본을 유지한 채 외부 STT(AssemblyAI) 변환 및 원본 비공개 보관 동의를 받는다. 동의하지 않으면 기기에서 녹음 파일을 바로 다운로드하거나 폐기하며 서버·외부 STT 요청은 0건이다.
2. 사용자의 명시적 STT 동의에서만 원본 음성·녹음 시각을 서버에 등록(`STORED`, `recordId` 발급)한다. 이후 서버가 저장된 원본(`AudioStorage`)을 직접 읽어 `TRANSCRIBING` 상태를 원자적으로 선점한 뒤 AssemblyAI STT 3.7로 전사한다. 전사 결과를 DB(`transcript_revision`, `utterance`)에 저장 완료한 뒤 즉시 AssemblyAI 삭제 API(`DELETE /v2/transcript/{id}`)를 호출해 외부 전사·오디오를 삭제하고 `PENDING_REVIEW`로 전환한다. (DB 저장 실패·폴링 오류·타임아웃 경로에서도 즉시 삭제를 시도한다.)
3. 검토 화면(`PENDING_REVIEW`)에서 사용자가 STT 원문을 보며 직원·고객·본인 역할을 지정하고 오인식 수정·화자 교정 및 **수동 개인정보 가림**을 수행한다. 검토 중 취소/폐기를 선택하면 해당 건(원본·대본)을 전체 삭제하고, 단순 이탈 시 전사 전·실패 건은 `STORED`/`FAILED`, 전사 완료 건은 `PENDING_REVIEW` 상태로 남아 내 기록에서 재개하거나 전체 삭제할 수 있다. 검토 완료(`REVIEWED`) 전 기록에는 녹음만 삭제를 제공하지 않고 전체 삭제만 허용한다.
4. 사용자가 ‘검토 완료하고 분석하기’(`mask_state = REVIEWED`)를 확정하면 가림 완료 대본과 상황 설명만 판단 LLM에 전달(`PROCESSING`)한다. 모델은 판정에 필요한 발언 근거를 반환하고 서버가 검증·판정한다.
5. 회원별 기록에서 전사 대기(`STORED`·`TRANSCRIBING`)·검토 대기(`PENDING_REVIEW`)·분석 중(`PROCESSING`)·완료·유보·실패 구분, 원본 재생·다운로드, 선택한 범위 삭제(검토 완료 건의 녹음만 삭제 / 건 전체 삭제)를 제공한다. 한 기록에 최종 결과는 최대 하나다.

ERD 검토안은 회원, 기록, 원본 메타데이터, 대본 버전과 발언, 분석 시도와 최종 결과, 근거와 건별 대화를 연관시킨다. 관계의 목적과 삭제 범위가 확정 사용자 정책을 만족하는지 확인한다. MySQL 예시 DDL과 비공개 객체 저장소 구성은 설계 자료이며 실제 제품·스키마 승인은 별도다. 별명 사전은 판정 등급이나 판정의 근거를 대체하지 않는다.

## 제안된 API 요약

기본 경로는 `/api/v1`. 아래 ID는 GitHub용 ID이며 원문은 각 기능 명세에 연결된다.

| 작업 | 제안 경로 | 조건/응답 예 | 요구사항 |
| --- | --- | --- | --- |
| 가입·세션 종료·탈퇴 | `POST /members`, `POST /sessions`, `DELETE /sessions/current`, `DELETE /members/me` | 가입 201, 로그인 200, 로그아웃/탈퇴 204. 탈퇴는 일부만 정리했을 때 204 아님. | [FR-001–004](account-recording.md#fr-001) |
| 비밀번호 변경·재설정 | `PATCH /members/me/password`, `POST /password-resets`, `POST /password-resets/confirm` | 변경/확인 204, 이메일 절차 접수 202. 만료·재사용 토큰 거절. | [FR-005–006](account-recording.md#fr-005) |
| 원본 등록·STT 전사 → 검토 확정 → 분석 | `POST /records` → `POST /records/{id}/stt` → `PUT /records/{id}/transcript/review` → `POST /records/{id}/analyses` | 외부 STT 동의 시 multipart `audio`·`recordedAt` 등록(201, `STORED`) 후, `POST /records/{id}/stt`가 서버에 저장된 원본을 읽어 `TRANSCRIBING` 선점·AssemblyAI 전사·DB 저장·외부 즉시 삭제 후 `PENDING_REVIEW` 전환. 검토 화면에서 화자·수정·수동 가림 확정(`REVIEWED`) 후 분석 접수(202). | [FR-010](account-recording.md#fr-010), [FR-012–015](analysis.md#fr-012), [FR-033](history-chat.md#fr-033) |
| 목록과 상세 | `GET /records`, `GET /records/{id}` | 소유권 확인, 최신순 목록과 상세 상태·결과/다음 단계. | [FR-029–031](history-chat.md#fr-029) |
| 대본 조회·역할·수정·검토 확정 | `GET /records/{id}/transcript`, `PUT /records/{id}/roles`, `PUT /records/{id}/transcript/review` | 대본 버전·발언 ID·화자·시간(`startMs`/`endMs`)·출처 조회, 직원·고객·본인 역할 지정(동일 화자 금지), 오인식 수정·문장 분할/병합·수동 가림 반영 및 검토 확정(`REVIEWED`). | [FR-013–014](analysis.md#fr-013), [FR-021](analysis.md#fr-021) |
| 보완·기술 재시도 | `POST /records/{id}/supplements`, `POST /records/{id}/retry` | 유보 건에 유효한 대본 버전과 수정 또는 맥락, 새 보완만 최대 2회. 재시도는 재시도 가능한 실패 건에서만. | [FR-016](analysis.md#fr-016), [FR-020–024](analysis.md#fr-020) |
| 원본 재생·다운로드·삭제 | `GET /records/{id}/audio`, `DELETE /records/{id}/audio`, `DELETE /records/{id}` | 바이너리 재생·첨부 구분, 원본만 삭제 뒤 녹음 접근 불가, 전체 삭제 때 대화 포함. | [FR-032–036](history-chat.md#fr-032) |
| 추가 질문·내역 | `POST /records/{id}/messages`, `GET /records/{id}/messages` | 완료된 소유 기록의 메시지 생성·시간순 조회. 별도 중복 `/chat` 경로를 가정하지 않음. | [FR-037–040](history-chat.md#fr-037) |

### 상태와 예외

- `STORED`(원본 저장·전사 전) → `TRANSCRIBING`(외부 STT 변환 중, 동시 요청 차단) → `PENDING_REVIEW`(전사 완료·대본/화자/수동 가림 검토 대기) → `PROCESSING`(AI 판정 처리) → `COMPLETED`(최종 결과)·`NEEDS_INFO`(유보)·`FAILED`(기술 실패)·`LIMIT_REACHED`(보완 한도 도달)로 분기한다.
- 등록 직후 이탈하거나 전사가 실패해 대본이 없는 건(`STORED`/`FAILED`, `current_version = 0`)은 `POST /records/{id}/stt`로 전사를 재시도하며, 이미 전사가 완료된 건(`PENDING_REVIEW` 이상, `current_version >= 1`)에 재전송이 오면 외부 STT를 다시 호출하지 않고 기존 대본을 반환한다.
- 최초 검토 확정(`PUT /records/{id}/transcript/review`)은 `PENDING_REVIEW`(및 구 호환 `NEEDS_ROLE`)에서만 허용하며, `NEEDS_INFO` 보완은 기존 대본 버전을 보존하고 새 버전을 생성하는 `POST /records/{id}/supplements`에서 처리한다. 검토 확정(`mask_state = REVIEWED`)과 유효한 역할 매핑이 완료되기 전에는 분석 요청과 녹음만 삭제(`DELETE /records/{id}/audio`)를 거절한다. 검토 화면에서 취소/폐기를 선택하면 `DELETE /records/{id}`로 전체 삭제한다. 반복 조회는 해당 기록에 한정하며 최종 확정 후 추가 분석·보완은 차단한다.
- 이 안의 접수 응답은 202이며 접수 후 처리가 실패하면 **상세 응답** 상태가 `FAILED`다. 유보는 HTTP 오류가 아니다. 잘못된 입력·미인증·타인 기록·삭제된 파일·상태 충돌·파일 제한·일시 장애를 성공으로 표시하지 않는다.
- 같은 전송의 응답만 유실되면 동일한 식별 키와 동일한 내용으로 재요청하는 안이다. 내용이 다른데 키가 동일하면 거절하며, 정당한 새 보완과 구별한다. 대본의 다른 기록·버전·화자 근거는 결과에 넣지 않는다.
- 유보의 외부 표현과 종료 문구, 소유권 오류 공개 범위·코드, 인증 방식, 폴링 간격, 원본 형식·용량의 구체 계약은 검토 사항이다. 신규 정책을 이 문서의 예로 확정하지 않는다.

### 대본 검토 확정 요청 필드

전사 완료 후 검토 확정(`PUT /records/{id}/transcript/review`) 요청에는 `employeeSpeaker`(`A`/`B`), `userSpeaker`(`A`/`B`), 수정·수동 가림이 반영된 `turns` 목록과 선택적 `contextRedacted`가 필요하다. `employeeSpeaker`와 고객 화자는 자동으로 반대 화자가 되며 동일 화자로 지정할 수 없다. 각 `turns` 항목은 `speaker`(`A`/`B`), `seqNo`, `redactedText`, `origin`(`STT`/`CORRECTED`/`MANUAL`), `maskMode`(`NONE`/`MANUAL`), `startMs`, `endMs`를 가진다. 검토 확정 시 서버는 `mask_state = REVIEWED`와 `confirmed_at`을 기록하며, 가림 전 원문을 별도 복제 저장하지 않는다.

### 모델 응답 구조 예시

아래는 가상 전표 응대 예시이며, 양쪽의 발언 ID는 해당 대본 버전에 존재한다고 가정한다. 모델의 `READY`는 서버가 최종 판정을 계산해도 되는 입력이라는 뜻이지, 그 자체가 최종 판정은 아니다.

```json
{
  "status": "READY",
  "employee": {"level":"NONE","types":[],"evidence":["E1"],"reason":"결제 확인 절차를 안내했습니다.","impact":null,"alternative":null},
  "customer": {"level":"MILD","types":["재촉"],"evidence":["C1"],"reason":"안내를 받은 뒤 비꼬는 말로 재촉했습니다.","impact":"직원의 대응을 탓하는 표현으로 들릴 수 있습니다.","alternative":"얼마나 기다리면 될까요?"},
  "empathy":"기다림과 응대 모두 답답할 수 있어요.",
  "advice":"확인에 걸리는 시간을 다시 짧게 안내해 보세요."
}
```

```json
{"status":"NEEDS_INFO","reason":"요청 전후의 안내가 누락됐습니다.","questions":["앞서 어떤 절차를 안내했나요?"]}
```

모델이 제공한 등급·유형·필수 필드와 근거의 화자·ID·버전을 서버에서 검증한다. 잘못된 유형이나 없는 근거를 화면에 표시하지 않는다. `NEEDS_INFO`는 필요한 질문만 남기고 최종 결과를 만들지 않는다. 지연·계약 불일치는 `FAILED`이며 보완 횟수를 변경하지 않는다.
