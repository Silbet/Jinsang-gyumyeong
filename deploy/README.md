# 운영 전 검증 순서

로컬 실행은 기존 초기화 검사만 사용한다. 운영 이미지는 명시적으로 prod 인수 하나를 사용한다.
요청 제한, 음성 검증, S3 구현을 각각 병합한 조합으로 스테이징에서 먼저 시험한다. 운영 프로필만으로 해당 기능이 생기지 않는다.

1. 전용 외부 MySQL에 jinsang_prod 스키마와 jinsang_service 계정을 만든다. 해당 스키마에만 마이그레이션과 앱 작업에 필요한 권한을 부여한다. JG_DB_HOST에는 JVM이 인증서를 신뢰하는 DB DNS 이름을 넣는다.
2. JG_DOMAIN의 DNS를 서버로 연결한다. 443만 공개한다. JG_TLS_DIR에 해당 이름의 공개 CA fullchain.pem과 privkey.pem을 두고 갱신 후 컨테이너를 교체한다. JG_SECRET_DIR에는 db-password, stt-key, analysis-key 파일만 개행 없이 두고 UID 10001에 읽기 권한만 준다. 두 디렉터리는 저장소 외부 절대 경로로 지정한다.
3. JG_ANALYSIS_ENDPOINT와 JG_ANALYSIS_MODEL, JG_AUDIO_BUCKET과 JG_AUDIO_REGION을 주입한다. 전용 버킷은 공개 접근과 버전 관리를 끄고 런타임 역할에 audio/ 접두사의 읽기·쓰기·삭제만 허용한다. 소셜 로그인과 SMTP는 도메인별 별도 설정 및 확인 전에는 활성화하지 않는다.
4. 저장소 루트에서 docker compose -f deploy/compose.yaml config -q 후 build, up -d를 같은 옵션으로 실행한다. HTTPS 상태 확인과 실제 브라우저 세션·업로드·삭제를 검증한다. 외부 모니터에서 /api/v1/health를 30초마다 확인하고 연속 3회 실패, 인증서 잔여 14일, 외부 삭제 수동 확인 건과 객체 삭제 재시도 누적을 담당자에게 알리도록 설정한다. 컨테이너 상태 검사 자체는 알림을 보내지 않는다.
5. 배포 전 DB 스냅샷을 만들고 관리형 DB의 일별 암호화 백업 및 시점 복구를 켠다. 분기마다 별도 네트워크의 새 DB로 복원해 마이그레이션 이력과 행 수를 비교한다. 복원본은 실버킷·외부 API와 연결하지 않는다. 삭제 요청을 재반영하고, 없어진 객체를 참조하는 기록과 재처리 큐를 대조한 뒤 전환한다. DB 복원으로 삭제된 음성은 복구되지 않는다. 복구 시간과 누락 범위를 남긴다.

## 스테이징 점검과 알림

V14와 V15 적용을 확인한다. 외부 감시 서버에서 JG_DOMAIN을 설정하고 Python 3으로
`python3 deploy/monitor.py`를 30초 간격으로 중복 실행 없이 예약한다. 종료 코드 2는
인증서 만료 임박 또는 3회 연속 장애다. 비정상 종료와 점검 누락도 감시 도구의 알림 대상에 넣는다.
`python3 -m unittest discover -s deploy`는 합성 장애와 복구를 검증한다.

운영과 격리 복원본에서 각각 읽기 전용 계정으로 `deploy/audit.sql`을 실행한다.
앞 5개 값이 0을 넘으면 마이그레이션 실패, 외부 정리, 원본 연결과 대기 작업을 점검한다.
기록·원본·메시지 3개 값은 동일 시점의 백업 기록과 대조한다. 복원 DB의 스케줄러를 실행하지 않는다.
관리형 DB의 백업 성공 시각과 복구 가능 시각을 매일 확인하고 24시간을 넘기면 알린다.

## 비공개 원본 정리 확인

마지막 조회는 앱에서 접근할 수 없는 객체 중 현재 업로드 예약을 제외한 수치다.
저장 중 중단된 파일도 포함해 회원 삭제 건수와 다를 수 있다.
최초 삭제 대기, 처리 중 또는 재시도 대기, 재시도 시각 도래 건으로 나눠 확인한다.
시도 횟수는 호출 전에 증가한다. 세 번 이상 시도한 뒤 재시도 시각도 지난 건은 별도 점검한다.
로그에서 `Private audio removal deferred`의 원인별 빈도를 확인한다.
S3_HTTP_403은 권한, S3_HTTP_404는 버킷과 경로, S3_CLIENT는 연결과 자격 증명을 확인한다.

`Private audio removal acknowledged`는 삭제 요청 성공(DELETE_ACCEPTED) 또는 명시적인
키 부재(KEY_ABSENT)를 확인하고 추적 행까지 정리했을 때 남긴다. 키와 회원 정보는 기록하지 않는다.
응답 건수는 로그 집계 기준이며 공급자의 물리 매체 파기나 백업 삭제를 증명하지 않는다.

## 배포 리허설과 운영 전환

GitHub Actions의 Production rehearsal은 GitHub 호스팅 Linux 러너에서만 실행한다.
실제 운영 이미지, 일회용 CA와 인증서, 외부 통신이 차단된 Docker 네트워크, MySQL 8.4,
S3 API 대역(Moto)을 사용한다. 사용자 가입과 세션, 합성 WAV의 검사·업로드·구간 조회·다운로드,
삭제 직후 접근 거절과 정리 후 키 부재, 삭제 이후 백업을 별도 스키마에 복원하는 과정을 확인한다.
실제 IAM이나 삭제 이전 시점의 백업을 복원할 때 삭제 이력을 재적용하는 과정은 별도 점검한다.

prod와 railway-demo의 HTTPS 응답에 HSTS 1일, 동일 출처 스크립트·마이크, blob 미디어 허용,
Pretendard 웹폰트(`https://cdn.jsdelivr.net`) 및 인라인 스타일 허용, 프레임 삽입 차단을 적용한다. 서브도메인 전체나 preload는 적용하지 않는다.
기존 서비스가 있는 환경에서는 스냅샷 복원 연습 후 배포하고, 실패 시 진입을 차단한 뒤
스키마 호환성이 확인된 이전 이미지로 되돌린다. DB와 외부 객체의 삭제 이력을 대조하기 전에는
복원본의 트래픽과 작업 스케줄러를 활성화하지 않는다.

<a id="railway-demo"></a>
## Railway 발표 시연 준비

이틀 동안 합성 데이터로 가입·로그인·녹음 저장·조회·삭제를 시연하는 전용 구성이다.
기본값에서는 외부 전사·분석을 호출하지 않는다. S3는 사용하지 않는다.
외부 API 사용을 승인하고 제공사별 잔액과 추가 결제 차단을 확인한 경우에만 앱 서비스의
비공개 변수로 `JG_DEMO_AI_ENABLED=true`, `JG_STT_ASSEMBLYAI_API_KEY`, `JG_ANALYSIS_API_KEY`,
`JG_ANALYSIS_MODEL`, `JG_ANALYSIS_ENDPOINT`를 함께 설정한 뒤 재배포한다.
전사는 AssemblyAI로, 분석은 gms.ssafy.io의 HTTPS 경로 중 /chat/completions 또는 /responses로
끝나는 주소로만 보낸다. 설정이 불완전하면 시작을 거부한다. 중단하려면 다섯 변수를 함께 제거하고 재배포한다.
공개 가입 계정도 요청할 수 있고 앱의 계정별 제한은 제공사의 결제 상한을 대신하지 않는다.
운영 데이터와 개발용 환경 파일을 가져오지 않는다. 공개 주소를 통한 가입 자체는 열려 있으므로
실제 개인정보나 대화는 입력하지 않고 리허설 이후에는 불필요한 공개 접속을 중단한다.

1. [무료 체험 조건](https://docs.railway.com/pricing/free-plan)과 계정의 플랜, 남은 크레딧,
   만료일, 서비스별 메모리 상한을 먼저 확인한다. 유료 워크스페이스, 결제나 업그레이드 요구,
   잔액 부족 시 진행하지 않는다. 재배포와 DB·볼륨도 잔액을 사용한다. 무료 체험이 비용을 보장하지 않는다.
2. 실제 시작 시 새 격리 프로젝트에 공식 `mysql:8.4` 이미지를 `mysql` 서비스로 추가한다.
   사설 이름이 `mysql.railway.internal`인지 확인하고 공개 TCP 프록시는 만들지 않는다.
   최초 기동 전에 `/var/lib/mysql`에 볼륨을 붙인다. `MYSQL_DATABASE`와 `MYSQL_USER`는 모두
   `jinsang_demo`로 지정하고 `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`는 서로 다른 임의의 비밀값을 생성한다.
   [시작 명령이 이미지 ENTRYPOINT를 대체](https://docs.railway.com/deployments/start-command)하므로
   `docker-entrypoint.sh mysqld --innodb-buffer-pool-size=64M --max-connections=25 --skip-log-bin --innodb-redo-log-capacity=32M`로 설정한다.
   500MB 시연 볼륨에 맞춰 바이너리 로그를 끄므로 시점 복구용으로 사용할 수 없다.
   기존 볼륨을 재사용하지 않는다. DB 내부 연결은 TLS 필수이며 서버 신원 검증은 하지 않는다.
3. 앱은 저장소 루트 기준으로 [설정 파일](../railway.toml)을 사용한다. Railway 서비스 설정에서
   Config File Path를 `/railway.toml`로 지정하고 PORT를 8080으로 설정한다.
   `JG_DEMO_DB_PASSWORD`에는 `${{mysql.MYSQL_PASSWORD}}` 참조만 사용한다.
   공개 도메인을 생성해 8080에 연결하고 `RAILWAY_PUBLIC_DOMAIN` 자동 제공을 확인한다.
   앱은 이 도메인과 Railway의 HTTPS 전달 헤더를 확인한다. 직접 TCP 공개와 다른 프록시는 지원하지 않는다.
   헬스 체크는 `healthcheck.railway.app`의 GET `/api/v1/health`만 별도로 허용한다.
   Dockerfile의 기본 명령은 prod이므로 배포 계획에서 시연용 시작 명령이 적용됐는지 확인한다.
   CLI 업로드 시 설정 파일이 무시될 수 있다. 별도 업로드 폴더에 Dockerfile이 복사하는 소스와
   빌드 파일만 넣고, 복사본에서만 EXPOSE를 8080으로 바꾸고 운영 TLS HEALTHCHECK를 제외한다.
   복사본의 마지막 줄은 아래와 같이 지정한다. 환경 파일이나 인증 정보는 업로드하지 않는다.
   ```dockerfile
   ENTRYPOINT ["java","-Xmx384m","-XX:ActiveProcessorCount=2","-XX:+ExitOnOutOfMemoryError","-jar","/app/service.jar","--spring.profiles.active=railway-demo"]
   ```
4. 자동 배포는 검증한 시연 브랜치에 연결한다. 팀에서 병합한 뒤 main 자동 배포를
   사용한다면 main의 GitHub Actions와 Wait for CI를 연결한다. PR 미리보기 복제는 사용하지 않는다.
   상태 API의 database UP, 모바일 HTTPS와 마이크, 세션 유지, 업로드·재생·삭제, 메모리와 잔액을 확인한다.
5. 종료 후 앱과 DB를 중단하고 잔여 볼륨의 사용량도 확인한다. 데이터 및 볼륨 삭제는 별도 승인을 받는다.
