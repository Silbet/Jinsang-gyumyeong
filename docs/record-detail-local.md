# 기록 상세 조회 · FR-031 (HIS-03)

[확정 기능 명세](planning/history-chat.md#fr-031)와 [API 검토안](planning/interfaces.md)을 바탕으로 한 백엔드 변경이다.
경로는 `GET /api/v1/records/{recordId}`이고, `recordId`는 기존 `analysis_session.id`다. 조회 자체는 스키마를 쓰지 않는다. 녹음 원본 보관의 별도 변경은 [모바일 녹음 안내](mobile-recording.md)를 참고한다.

- 공통 SessionAuth를 사용하는 기존 로그인 세션의 활성 회원만 요청할 수 있다. 요청에서 회원 ID를 받지 않는다. 본인 기록만 조회하고, 다른 회원의 기록·미수신·삭제 중인 기록과 존재하지 않는 기록은 모두 404 `RECORD_NOT_FOUND`다.
- 활성 세션이 없거나 비밀번호가 변경되어 예전 세션이 만료된 경우 401 `AUTH_REQUIRED`, 올바른 양의 정수 ID가 아니면 400 `INVALID_RECORD_ID`다. 응답은 저장하지 않도록 `Cache-Control: no-store`를 보낸다.
- 200 응답은 `recordId`, `status`, UTC의 `recordedAt`·`savedAt`, 원본 여부 `hasAudio`, 가림 검토한 `transcript`, 최종 `result`, 추가 질문 `missing`, 남은 보완 횟수 `supplementRemaining`이다. 목록과 상세 모두 활성 음성에 실제 원본과 전사 동의 시각이 있어야 재생·다운로드를 표시한다. 미저장·삭제 중인 음성은 `hasAudio: false`지만 저장된 대본·결과 조회는 유지된다.
- 미완료 상태는 `TRANSCRIBING`, `PENDING_REVIEW`를 포함한 실제 상태를 반환한다(만료된 작업은 DB를 바꾸지 않고 `FAILED`로 표시한다). `LIMIT_REACHED`는 목록 API 기반과 같은 `NEEDS_INFO`로 표현하며 `supplementRemaining`은 `0`이다. 완료된 결과가 아니면 `result: null`이다. 완료 결과에는 반드시 해당 결과가 사용한, 확인된 버전의 대본을 붙인다. 저장 데이터가 일치하지 않으면 결과를 지어내지 않고 503 `RECORD_RESULT_UNAVAILABLE`을 보낸다.
- 현재 분석 형식의 결과에는 `findings`와 `response`가 포함된다. 맥락이 부족하면 최종 `result` 없이 질문을 `missing`으로 반환한다. 전사 중에는 `TRANSCRIBING`, 검토 대기는 `PENDING_REVIEW`이며 검토 전 대본은 본인의 전용 `GET /api/v1/records/{recordId}/transcript`에서만 조회한다.
- 가림 검토가 끝나지 않은 버전은 노출하지 않고, 발언은 확인된 가림 발언만 순서대로 보낸다. 원본 파일 주소·경로·바이너리, 전송 지문, 비밀번호 정보, 미검토 대본, 분석 모델 내부 데이터는 반환하지 않는다.

검증 명령은 `backend/`에서 `./mvnw -Dtest=RecordDetailH2Test test` (Windows: `.\mvnw.cmd -Dtest=RecordDetailH2Test test`)다.
이 테스트는 실제 HTTP 핸들러와 격리된 H2용 필드 구조를 검사한다. 격리 MySQL에서 `RecordDetailMySqlTest`가 현재 브랜치의 전체 마이그레이션 및 상세 조회를 검사하며 STT·녹음·작업 복구 회귀도 CI에서 별도로 실행한다.
