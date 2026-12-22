# 진상규명 협업 규칙

음성 대화를 AI로 분석해 사용자의 대응을 돕는다. 백엔드는 Java / Spring Boot를 사용한다.
설명과 작업 보고는 한국어로 작성한다.

## 작업 시작

- Git 상태와 관련 이슈·PR을 확인한다. 다른 작업자의 변경을 보존하고 담당 파일만 스테이징한다.
- 문서 경로와 항목을 알면 바로 연다. FR 번호만 알면 [기획 목차](docs/planning/README.md)에서 해당 ID를 찾고, 작업명만 알면 [작업별 문서 인덱스](docs/README.md)에서 해당 행을 선택한다.
- 프론트엔드 UI·문구·검수 작업 시 [디자인 시스템](docs/design/DESIGN.md), [UX Writing](docs/design/UX-WRITING.md), [화면별 시각·상태 명세](docs/design/SCREEN-SPEC.md), [검수 체크리스트](docs/design/REVIEW-CHECKLIST.md)를 기준으로 따른다.
- 기능 작업은 관련 확정 명세와 적용되는 결정만 읽는다. 회의록과 초안은 참고용이다. 목차에 경로가 없거나 링크가 깨졌을 때는 관련 폴더부터 검색한다.
- 문서를 추가·이동·삭제하면 [목차 관리 기준](docs/README.md#index-maintenance)에 따라 링크를 함께 갱신한다.
- 요구사항 ID가 있으면 이슈·PR에 연결한다. 명세가 없거나 이슈·코드와 충돌해 동작이 달라질 때는 결정이 필요한 부분만 질문한다.
- 승인된 범위 안에서 구현한다. 주요 의존성 도입, 호환성이 깨지는 변경, 데이터 삭제, 이력 재작성은 사전 승인을 받는다.

## GitHub

작업과 게시 범위를 승인받은 뒤 이슈 → 최신 main에서 브랜치 생성 → 구현·검증 → 기능별 커밋 → 푸시 → PR 순으로 진행한다. 후속 수정은 기존 브랜치와 PR을 갱신한다.

- 이슈·PR 제목은 `[Feature] 한글 요약`, 브랜치는 `feat/12-recording-upload`, 커밋은 `feat: 한글 요약` 형식이다. 이슈 번호는 브랜치와 PR 본문에만 넣는다.
- 유형은 Feature, Fix, Design, Refactor, Style, Test, Docs, Chore다. 브랜치·커밋은 소문자로 쓰고 Feature는 feat로 줄인다. 화면 변경은 Design, 코드 서식은 Style이다.
- CLI·API로 작성할 때도 `.github/ISSUE_TEMPLATE/`의 해당 유형과 `.github/pull_request_template.md`를 따른다. 이슈 생성·제목 수정 시 GitHub Actions가 제목 접두사에 맞춰 유형 라벨을 지정한다.
- 이슈에 범위와 검증 가능한 완료 조건을 남긴다. PR은 기존 문제와 해결 후 동작부터 설명하고, 완결 시 `Closes #12`, 부분 해결 시 `Refs #12`로 연결한다.

## 구현과 검증

- Java는 Google Java Style 기반으로 들여쓰기 4칸, 줄당 120자 이내를 권장한다. 패키지는 소문자, 클래스는 PascalCase, 변수·메서드는 camelCase, 상수·열거값은 UPPER_SNAKE_CASE를 쓴다.
- Spring은 생성자 주입을 사용한다. 역할에 따라 RecordingController, RecordingService, RecordingRepository, CreateRecordingRequest, RecordingResponse처럼 이름을 짓는다.
- 실제 음성·대화·개인정보·인증 정보를 로그, 테스트 데이터, 저장소, 이슈·PR에 남기지 않는다. AI 응답은 형식을 검증하고 오류·지연을 처리한다. 분석 결과를 사실로 단정하지 않는다.
- 완료 조건별로 정상·예외·회귀 동작을 확인한다. 실제 명령과 결과를 기록하고 미검증 항목은 이유와 확인 방법을 적는다.
- API·DB·설정·AI 처리 방식 변경 시 관련 문서를 함께 갱신한다. 구현에 맞추려고 확정 기획을 임의로 바꾸지 않는다.

## 리뷰와 병합

- 모든 PR은 AI가 이슈와 확정 명세를 기준으로 실제 diff, 호출부, 테스트를 독립 검토한다. PR 설명만으로 통과를 판단하지 않는다.
- 발견 사항은 심각도, 파일·줄, 발생 조건, 영향, 수정 제안 순으로 적는다. 문제가 없어도 검토 범위와 미검증 사항을 밝힌다.
- Critical(보안·데이터 유실·장애)과 Major(기능 오류·요구사항 누락·회귀)는 병합 전에 해결한다. Minor는 수정 권장, Suggestion은 선택 사항이다.
- main에 직접 푸시하지 않는다. 병합은 사람이 최종 결정하고 Squash and Merge를 사용한다.
