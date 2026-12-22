# Local authentication setup

Use this with the repository's local Spring Boot REST, Vue and MySQL development setup. No deployment is configured here. Start the backend from its backend directory so the local profile can load the repository-root, Git-ignored .env.

Email signup, sign-in, sign-out, session restoration and password change work without using any provider credentials. Social sign-in and reset delivery start disabled.

## Optional social sign-in

For each enabled provider, set JG_OAUTH_<PROVIDER>_ENABLED=true, JG_OAUTH_<PROVIDER>_CLIENT_ID and JG_OAUTH_<PROVIDER>_CLIENT_SECRET, replacing <PROVIDER> with GOOGLE, KAKAO or NAVER. Set JG_OAUTH_ORIGIN=http://127.0.0.1:5173 (adjust the port consistently). This local implementation requires the exact IPv4 loopback origin. Register the matching callback /api/login/oauth2/code/google, /api/login/oauth2/code/kakao or /api/login/oauth2/code/naver at that origin. For Kakao use the REST API key as client ID and enable OpenID Connect. For Naver use PC web. Use development OAuth clients and approved test accounts; never add credentials to Git, logs, frontend variables or screenshots.

Google requests only the openid scope. For a new social-only user, the first successful OAuth sign-in creates the member; later sign-ins with the same provider account reuse it. To retain an existing email/password account, log in with email and use explicit account linking instead. Accounts are never merged by email. A social-only account uses its original provider and does not have local email/password recovery.

## Optional password reset delivery

Set JG_AUTH_RESET_MAIL_ENABLED=true plus JG_AUTH_RESET_BASE_URL and JG_AUTH_RESET_MAIL_HOST, JG_AUTH_RESET_MAIL_PORT, JG_AUTH_RESET_MAIL_FROM and JG_AUTH_RESET_MAIL_SECURITY. For authenticated SMTP use starttls or tls and also set JG_AUTH_RESET_MAIL_USERNAME and JG_AUTH_RESET_MAIL_PASSWORD. The local (plaintext test) mode accepts loopback IPs only. Use a test mailbox you control; keep real values out of version control. Do not interpret acceptance by the reset endpoint as delivery. Check the mailbox itself and confirm the delivered link expires, works only once and revokes prior sessions.

The shared application.yml binds JG_AUTH_RESET_* for all profiles. Only the local profile imports ../.env. Two workers process a queue of up to 32 waiting requests. Concurrent requests for the same normalized email share a job. A single remote address can have four jobs outstanding. Check proxy and shared network behavior before deployment. Shutdown waits up to 30 seconds for accepted work.

## Database and review

Flyway V3 adds social identities, V4 adds password reset state, and V5 allows an absent email for social-only members while keeping unique registered email addresses. Use a dedicated development database; do not point this branch at an operational database or share one with an older branch.

The latest team plans govern the release scope. External deployment requires its own HTTPS origin, cookie and provider policy review. Recording, cloud STT, audio uploads and analysis are not part of this change.

## 회원 탈퇴 (AUTH-04)

계정 → 회원 탈퇴에서 삭제 대상을 읽고 ‘회원 탈퇴’를 입력한다. 이메일 계정은 현재 비밀번호를 확인하며 소셜 전용 계정은 로그인 후 5분 이내에 진행한다. 취소하면 서버 요청을 보내지 않는다.

동일 출처에서 세션과 `X-Jinsang-Request: 1`을 포함해 `DELETE /api/v1/members/me`로 JSON을 보낸다. 요청 필드는 화면에 표시한 계정의 `memberId`, 확인 문구 `confirmation`, 이메일 회원의 `currentPassword`다. 서버는 세션의 회원을 기준으로 잠그고 화면의 회원 번호와 현재 인증 버전을 재확인한다.

- 204이면 계정과 소셜 연결, 비밀번호 재설정 정보, 원본, 대본, 판정, 근거, 채팅과 업로드 키가 한 트랜잭션에서 삭제됐다. 현재 세션은 종료되고 이전 세션도 다음 인증에서 거부된다.
- 400은 확인 문구 또는 비밀번호 불일치, 401은 세션 불일치, 403은 출처 불일치 또는 소셜 재로그인 필요, 409는 전사·분석 중이다. 처리 중인 작업이 끝난 뒤 다시 시도한다.
- 삭제 중 예외가 발생하면 전체 트랜잭션을 되돌린다. 네트워크 오류만으로 성공을 표시하지 않는다. 외부 소셜 서비스의 회원 계정은 유지된다.
