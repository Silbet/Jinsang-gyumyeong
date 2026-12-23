# 진상규명 | 로컬 개발 환경

[작업별 문서 인덱스](docs/README.md) · [기획 목차](docs/planning/README.md) · [협업 규칙](AGENTS.md)

**Vue 3 → Spring Boot REST → MySQL** 연결을 확인하는 개발용 시작점입니다.

[휴대폰 실행과 검증 절차](docs/mobile-recording.md) · [회원과 로그인](docs/auth-local.md) · [기록 상세 API](docs/record-detail-local.md)

이메일 계정 또는 설정된 Google·Kakao·Naver로 로그인하면 녹음, 내 기록, 계정 화면을 사용할 수 있습니다. 직접 녹음하거나 기기에서 녹음 파일을 선택할 수 있습니다. 녹음 후 기기에 저장하거나 폐기할 수 있고, 동의한 경우에만 서버에 원본을 보관하고 AssemblyAI로 전송합니다. 화자와 대본을 검토하고 개인정보를 직접 가린 뒤 분석하면 같은 화면에서 결과와 근거를 볼 수 있습니다. 외부 연동 설정이 없으면 해당 단계에서 멈추며 예시 결과를 대신 표시하지 않습니다.

### 시연 기준 · 2026-12-23

현재 MySQL 스키마는 **V15**입니다. 아래 개발 설정 표는 V12 당시 기준입니다. V13은 외부 전사 식별자 비교, V14는 비공개 객체 보관과 삭제 재시도, V15는 전사·판정 작업 접수와 복구를 추가합니다. 새 마이그레이션은 V16부터 사용하세요.

| 순서 | 화면에서 확인할 것 | 서버 동작과 저장 위치 |
| --- | --- | --- |
| 1 | 이메일 또는 활성화된 소셜 로그인 | 세션을 복원한 후 본인 기록만 조회 |
| 2 | 10분 이내 녹음 또는 파일 선택(최대 25MiB) → 미리 듣기 → 동의 | 동의 후 POST /api/v1/records로 저장. 원본은 기본 개발 환경에서 DB, 운영 프로필에서 비공개 S3에 보관 |
| 3 | 대본 생성과 화자 확인 | POST /api/v1/records/{id}/jobs로 STT 접수 → AssemblyAI → transcript_revision 및 utterance 저장 → 외부 삭제 요청. 미확인 건은 external_cleanup에서 재처리 또는 수동 확인 |
| 4 | 직원·본인 지정 → 대본과 설명을 직접 가림 → 검토 확정 | PUT /api/v1/records/{id}/transcript/review 이후 POST /api/v1/records/{id}/jobs로 ANALYSIS 접수. 한쪽에 직접 추가한 발언만 남으면 검토 화면에서 안내하고 기존 확정본은 외부 호출 없이 유보 |
| 5 | 양측 등급과 근거 → 보완 또는 결과 | analysis_result 및 analysis_evidence 조회. 유보 시 같은 기록에서 최대 두 번 보완 |
| 6 | 완료한 기록에서 추가 질문 → 다시 열기 | /api/v1/records/{id}/chat에서 질문과 답변을 한 쌍으로 저장하고 조회. 기존 판정은 유지 |
| 7 | 내 기록 → 재생·다운로드 → 삭제 범위 확인 | 검토 완료 후 원본만 삭제 가능. 전체 삭제 시 대본·결과·대화도 제거 |

[녹음과 API](docs/mobile-recording.md) · [운영 배포와 복구](deploy/README.md). 최초 텍스트 직접 입력은 지원하지 않습니다. 원본은 동의 후 외부 전사 서비스에 전달됩니다. 대본과 상황 설명은 직접 가려 주세요. 추가 질문도 개인정보를 확인한 뒤 보내야 합니다.

## 처음 실행하기 · Windows PowerShell

팀 Notion 아키텍처의 시연 런타임은 JDK 21입니다. 로컬은 Java 17 바이트코드로 빌드하고 JDK 17과 21에서 검증했습니다(JRE만으로는 컴파일 불가). Node.js 24 LTS와 npm, Docker Desktop의 Linux 컨테이너와 Compose가 필요합니다. Maven은 프로젝트의 Wrapper가 내려받습니다. 처음에는 인터넷 연결이 필요합니다. 아래 세 터미널은 **각각 저장소 루트**에서 시작하세요.

**① Docker Desktop을 실행하고 DB부터 준비합니다.**

```powershell
java -version
javac -version
node -v
npm.cmd -v
docker compose version
node scripts/init.mjs
docker compose config --quiet
docker compose up -d --wait --wait-timeout 240 db
docker compose ps
```

- `init.mjs`는 루트에 `.env`를 만들고 앱·관리자용 임의 비밀번호를 각각 생성합니다. 기존 파일은 덮어쓰지 않습니다. 값이 들어 있는 파일이나 `docker compose config` 전체 출력은 공유하지 마세요.
- `db`가 **healthy**이면 다음 단계로 갑니다. 기존 PC의 MySQL(일반적으로 3306)과 분리한 3307 포트, 전용 볼륨을 씁니다. 기존 DB에 개발 스키마를 덮어쓰지 않습니다.
- 일반 앱 실행은 `local` 프로필에서만 가능해요. `127.0.0.1:<DB_PORT>/jinsang_dev`와 해당 DB에만 권한이 있는 `jinsang_app`을 사용합니다. `DB_NAME`·`DB_USERNAME`은 기본값 그대로 두세요. 포트를 바꾸려면 루트 `.env`의 `DB_PORT`에 3306을 제외한 1~65535 사이의 사용하지 않는 값을 지정하고 기존에 내보낸 `DB_PORT`가 있다면 지우세요. 다른 DB가 아닌 이 프로젝트의 Docker 포트여야 합니다.
- 기존 자동 생성 비밀번호는 그대로 쓸 수 있어요. 직접 지정하는 경우 `DB_PASSWORD`는 영문·숫자와 `._!@%+=:-`만 지원하고, 값 바깥의 한 쌍의 작은따옴표 또는 큰따옴표는 허용합니다. 루트 비밀번호는 백엔드가 사용하지 않습니다.

**② 두 번째 창에서 백엔드를 실행합니다.**

```powershell
cd backend
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run
```

기본 프로필은 `local`입니다. 작업 디렉터리가 `backend/`여야 상위 폴더의 `.env`를 읽습니다. IDE에서도 이 경로를 작업 디렉터리로 지정하세요. 앱이 DB·Flyway 설정을 고정하므로 이전 작업에서 가져온 `SPRING_DATASOURCE_*`, `SPRING_FLYWAY_*`, `SPRING_JPA_*`, `SPRING_JTA_*`, `SPRING_SQL_INIT_*` 등의 값을 지우거나 새 터미널을 사용하세요. 일반 실행 중 충돌이 발견되면 연결하기 전에 중단합니다. Flyway가 같은 앱 연결로 기존 `jinsang_dev`에만 적용되며 스키마를 새로 만들지 않습니다. 서버가 뜨면 [REST 연결 점검](http://127.0.0.1:8080/api/v1/health)을 열 수 있습니다.

**③ 세 번째 창에서 프론트엔드를 실행합니다.**

```powershell
cd frontend
npm.cmd ci
npm.cmd test
npm.cmd run build
npm.cmd run dev
```

로컬 개발 서버의 [http://127.0.0.1:5173/?view=health](http://127.0.0.1:5173/?view=health)에서 **개발 환경이 준비됐어요**가 보이면 성공입니다. 첫 번째 창에서 `node scripts/smoke.mjs`도 실행하세요. Vue HTML, 백엔드 직통, Vite 프록시 경유 API 3개가 모두 `OK`여야 합니다.

macOS·Linux에서는 `npm.cmd` 대신 `npm`, `.\mvnw.cmd` 대신 `./mvnw`를 씁니다. 실행 권한이 없는 압축 사본에서는 `sh mvnw`도 가능합니다.

## 다시 켜기와 종료

| 순서 | 위치 | 실행 |
| --- | --- | --- |
| 1 | 루트 | `docker compose up -d --wait --wait-timeout 240 db` |
| 2 | `backend/` | `.\mvnw.cmd spring-boot:run` |
| 3 | `frontend/` | `npm.cmd run dev` |
| 4 | 루트 | `node scripts/smoke.mjs` |

앱 두 창에서 각각 Ctrl+C로 종료한 뒤 루트에서 `docker compose stop db`를 실행합니다. 볼륨은 그대로 유지됩니다. 프론트 의존성이 바뀌면 `npm.cmd ci`를 다시 실행합니다.

## 연결 구조와 개발 원칙

| 구간 | 기준 |
| --- | --- |
| Vue 3.5.47 · Vite 8.4.4 | `frontend/`에서 상대 경로 `/api` 사용. 개발 5173, 빌드 미리보기 4173 모두 8080으로 프록시합니다. 브라우저에 DB 비밀번호를 전달하지 않습니다. |
| Spring Boot 3.5.16 · Spring AI 1.0.3 | `backend/`에서 Java 17 대상으로 컴파일합니다. 로컬 서버는 127.0.0.1:8080에만 연결합니다. AI 판정은 Spring AI Tool Calling(`spring-ai-starter-model-openai`, 기본 자동 설정 비활성)으로 `rules-v1.json` 기준을 조회합니다. Maven Wrapper 3.3.4가 Maven 3.9.16의 SHA-256을 확인합니다. |
| MySQL 8.4 | 127.0.0.1:3307 → 컨테이너 3306, DB `jinsang_dev`, 앱 계정 `jinsang_app`, UTF-8 4바이트(`utf8mb4`), 연결 시간대 UTC입니다. 관리자 비밀번호는 앱 로그인에 쓰지 않습니다. |
| DB 변경 | 공용 V1과 MySQL용 V2~V12를 순서대로 적용합니다. 기존 버전은 그대로 두고 후속 변경을 V13 이상으로 추가하세요. |

- `GET /api/v1/health`는 단순 접속이 아니라 V1이 만든 `app_health_probe`의 한글·4바이트 문자를 직접 읽습니다. 정상은 HTTP 200 `{"status":"UP","database":"UP"}`입니다. 실행 중 DB가 끊기거나 값이 손상되면 HTTP 503 `{"status":"DOWN","database":"DOWN"}`입니다. 시작할 때 DB가 없으면 서버 자체가 시작되지 않을 수 있습니다.
- 과제 필수는 Spring Boot REST와 Vue입니다. 이 프로젝트는 쓰기·엔티티에 Spring Data JPA를, 내부 「내 분석 기록 검색」 한 건에 MyBatis 3.0.5를 사용합니다. 연결 점검은 기존 Spring JDBC를 유지합니다. MySQL 운영 선정·인증·배포를 확정한 것은 아닙니다.
- 기본 local 프로필은 개발용입니다. 운영은 별도 prod 컨테이너에서만 시작하세요. 로컬 HTTP 환경에 실사용 음성·대화·개인정보를 넣거나 포트를 외부로 공개하지 마세요.

### 진상 도감 API

로그인 후 `GET /api/v1/behavior-dex`로 6개 분류 42종과 달성률을 조회한다. 각 항목의 `ruleIds`, `severityLevel`, `safetyAlert`는 공개하며 안전 경보에는 캐릭터를 표시하지 않는다.
`POST /api/v1/behavior-dex/{code}/quiz`에 `{"selectedIndex": 0}`처럼 0\~2의 보기 번호를 보낸다. 코드는 A01\~D08, E01\~E06, F01\~F04를 사용한다. 정답을 맞힌 회원에게만 판단 근거와 경계 사례, 대응법, 해설을 공개한다.

## JPA + MyBatis의 경계

- [FR-029·030](docs/planning/history-chat.md#fr-029)과 [NFR-003](docs/planning/quality.md#nfr-003)에 따라 세션의 활성 회원으로 기록을 조회합니다. 목록은 MyBatis, 대본·화자 검토는 JPA, 원본과 분석 결과의 원자적 저장은 Spring JDBC로 구현합니다.
- JPA 저장소는 `analysis_session`의 관리 엔티티를 저장합니다. MyBatis는 조회 SQL 한 개입니다. 같은 DataSource와 JPA 트랜잭션을 공유합니다. 같은 트랜잭션에서 MyBatis 조회 전 JPA 변경을 읽어야 한다면 먼저 flush하세요.
- 시간 범위는 저장 시각 UTC 기준 **이상 / 미만**이며 날짜·상태·최종 판정 필터는 선택입니다. 페이지 크기는 1~100이고 저장 시각, ID를 내림차순으로 사용합니다. 커서는 같은 회원과 검색 조건에서만 재사용합니다.
- 삭제 중인 기록·회원과 미저장 건을 제외하고, 원본이 삭제 중이거나 없으면 보유 여부만 `false`로 반환합니다. 최종 판정은 완료 건의 FINAL 결과만 표시합니다. `LIMIT_REACHED`는 판정 없이 `NEEDS_INFO`로 읽습니다. 원본·대본·텍스트·파일 경로는 조회 대상이 아닙니다.
- V2는 팀 ERD의 기본 테이블, V3~V5는 인증, V6는 전사·검토 상태, V7은 비공개 녹음 저장 테이블, V8은 작업 만료 복구, V9는 보완 요청 중복 방지, V10은 전체 삭제 후 늦게 도착한 재전송 차단을 담당합니다. V11은 외부 삭제 복구, V12는 판단 규칙 버전, V13은 외부 ID와 해시의 대소문자 구분을 담당합니다. V14는 private_audio_object, V15는 record_job과 record_job_gate를 추가합니다. Hibernate는 매핑만 검증합니다. 수동으로 만든 같은 이름의 테이블이 있으면 시작 전에 확인하고 기존 볼륨은 보존하세요.

### 말투 세탁소 API

로그인 후 `POST /api/v1/tone-laundry/rewrite`에 `rawText`(앞뒤 공백 제거 후 2~300자), `confirmed: true`, `situation`(GENERAL·REFUND·WAIT·POLICY·CLOSING·RUDE·RULE), `channel`(SPOKEN 기본값 또는 WRITTEN)을 보낸다.
응답은 적용한 채널과 세 문구, 팁, 변환 방식(AI 또는 RULE_GUIDE)을 포함한다. 위험 표현이 감지되면 `safetyMode`가 참이며 `safetyNotice`를 문구보다 먼저 표시한다.

### DB 통합 테스트

기본 `.\mvnw.cmd clean verify`는 일반 시작 보호와 H2의 V1/health 회귀를 검사합니다. 일반 앱에서 테스트 프로필을 활성화하는 대신 테스트 명령을 사용하세요. 별도 테스트 DB의 포트·계정·암호를 현재 터미널의 `JG_MYSQL_IT_PORT`, `JG_MYSQL_IT_USER`, `JG_MYSQL_IT_PASSWORD`에 지정하면 같은 명령으로 MySQL 검색도 검증합니다. `JG_MYSQL_IT_PORT`가 없을 때만 MySQL 통합 테스트를 건너뜁니다. 값이 비어 있거나 1~65535 범위의 정수가 아니면 접속 전에 실패합니다. 테스트는 기본 `.env`를 읽지 않습니다. 테스트 코드에 JDBC URL·계정과 Flyway의 연결·스키마를 지정해 H2의 `public` 또는 `127.0.0.1`의 `jinsang_it`를 사용합니다. Flyway는 다른 스키마를 자동 생성하지 않습니다. 운영 계정이나 운영 설정을 넘기지 마세요. 새 테스트 전용 터미널을 사용하고, `SPRING_DATASOURCE_*`, `SPRING_FLYWAY_*`, `SPRING_APPLICATION_JSON`, `SPRING_CONFIG_*`나 Java 실행 옵션이 테스트 연결 설정을 덮어쓰지 않는지 확인하세요. 테스트용 스키마와 해당 스키마 전용 계정을 미리 만들고, 테스트 종료 후 환경 변수 값을 지우세요. 운영 DB나 `jinsang_dev`에 테스트 데이터를 넣지 마세요.

### GitHub Actions 검증

개발 코드가 바뀐 main 대상 PR과 main 푸시에서 백엔드·H2와 프론트엔드 테스트·빌드를 실행합니다. MySQL 작업은 임시 8.4.13 서비스에 저장소의 공용 및 MySQL 전용 Flyway 마이그레이션을 모두 적용합니다. 전용 계정과 무작위 호스트 포트로 격리한 통합 테스트를 실행하고 모바일 화면을 모사한 Chrome에서 합성 음성을 녹음합니다. 빈 Compose DB를 따로 띄워 개발 서버와 휴대폰용 HTTPS 실행 명령도 점검합니다. 실제 회원 정보, 저장소 비밀값, 로컬 설정은 사용하지 않습니다.

## 문제가 생기면

| 증상 | 확인할 부분 |
| --- | --- |
| Docker 엔진 연결 오류 | Docker Desktop이 완전히 시작된 뒤 `docker info`를 확인합니다. Compose 버전 조회만으로 엔진 실행 여부를 알 수는 없습니다. |
| 포트 사용 중 | 3307 충돌은 루트 `.env`의 `DB_PORT`를 바꿉니다. 루트에서 `docker compose up -d --wait --wait-timeout 240 db`를 다시 실행한 다음 백엔드를 재시작합니다. 단순 `restart`는 포트 매핑을 바꾸지 않습니다. 8080·5173은 기존 프로세스의 용도를 확인하세요. |
| `Local database startup blocked` | `local` 프로필인지, `backend/`에서 실행했는지, 루트 `.env` 값과 상속된 Spring DB 설정을 확인합니다. 에러에 표시된 설정을 정리하고 정상이던 기존 DB에 연결 설정을 옮기지 마세요. |
| 비밀번호 오류·DB 비정상 | `.env`와 최초 볼륨의 계정이 일치해야 합니다. 파일만 바꿔도 기존 DB 비밀번호는 바뀌지 않습니다. 원래 설정을 복구하고 관리자와 확인하세요. 볼륨을 삭제하지 마세요. |
| Vue에서 API 오류 | 먼저 8080의 진단 주소를 확인합니다. 직접 접속이 되면 Vite 프록시와 5173을, 안 되면 DB 상태 및 백엔드 기동 로그를 확인하세요. 복구 후 **다시 확인**을 누릅니다. |
| Maven·npm 실행 오류 | `JAVA_HOME`이 JDK를 가리키는지, `javac -version`과 `java -version`이 일치하는지 확인합니다. PowerShell에서 npm 스크립트가 차단되면 위의 `npm.cmd`를 사용합니다. |

## 검증 기록 · 2026-12-17

- 격리 환경: OpenJDK 21.0.13.1(컴파일 대상 17), Node.js 24.24.0, npm 11.21.3, MySQL Community Server 8.4.13, Compose 5.8.1.
- `./mvnw clean verify`: 테스트 전용 H2에서 마이그레이션·정상 응답·점검 행 누락·문자 손상·POST 거절 검증(당시 4건, 이후 최종 5건). `npm ci`, `npm test`(3건), `npm run build` 통과.
- `docker compose config --quiet`로 구성 검증. 격리 환경에서는 컨테이너 대신 실제 MySQL 바이너리로 빈 DB에 V1을 적용했습니다. REST와 Vite 프록시 양쪽에서 200 응답, 테스트 값 손상 시 503, 복원 후 재연결을 확인했습니다.
- Spring Boot가 관리하는 Flyway 11.7.2는 MySQL 8.4가 자체 검증 범위(8.1)보다 높다는 경고를 표시했습니다. V1 적용은 성공했습니다. 향후 스키마 변경 시에도 실제 MySQL에서 검증하세요.


### Windows 로컬 검증

- Windows: JDK 17, Node.js 24.18.1, npm 11.16.0, Docker Compose 5.0.0, MySQL 8.4.13. 기존 MySQL 3306과 분리된 127.0.0.1:3307을 사용했습니다.
- 실행 보호를 포함해 Windows에서 로컬 시작 설정 검증 42건, H2 5건, 전용 MySQL 통합 6건을 확인했습니다. `npm.cmd test` 3건 및 Vite 빌드, 새 Compose DB의 V1/V2 적용과 REST 직통·Vue 프록시 연결도 확인했습니다.
- 첫 이미지 실행에서는 DB 초기화가 길어질 수 있어 Compose 시작 유예와 대기 시간을 늘렸습니다. 기존 개발용 볼륨에 재기동 시 준비 상태를 확인했습니다.

### 단일 서버 요청 한도

환경 변수 `JG_LIMITS_ENABLED=true`로 켭니다. 분 단위로 IP별 로그인 15회, 가입 6회, 업로드와 AI 각 40회까지 허용합니다.
회원별 업로드 6회, AI 합산 12회이며 각각 동시 HTTP 요청은 2개입니다. 초과 시 429와 Retry-After 60초를 반환합니다.
재설정 메일에는 별도 제어가 적용됩니다. 재시작 시 카운터가 초기화됩니다. 여러 서버에서는 공용 게이트웨이 한도가 추가로 필요합니다.
프록시 환경에서는 신뢰할 수 있는 경계에서 실제 클라이언트 주소를 복원하세요.
