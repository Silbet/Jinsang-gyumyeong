# Local authentication setup

Use this with the repository's local Spring Boot REST, Vue and MySQL development setup. No deployment is configured here. Start the backend from its backend directory so the local profile can load the repository-root, Git-ignored .env.

Email signup, sign-in, sign-out, session restoration and password change work without using any provider credentials. Social sign-in and reset delivery start disabled.

## Optional social sign-in

For each enabled provider, set JG_OAUTH_<PROVIDER>_ENABLED=true, JG_OAUTH_<PROVIDER>_CLIENT_ID and JG_OAUTH_<PROVIDER>_CLIENT_SECRET, replacing <PROVIDER> with GOOGLE, KAKAO or NAVER. Set JG_OAUTH_ORIGIN=http://127.0.0.1:5173 (adjust the port consistently). This local implementation requires the exact IPv4 loopback origin. Register the matching callback /api/login/oauth2/code/google, /api/login/oauth2/code/kakao or /api/login/oauth2/code/naver at that origin. For Kakao use the REST API key as client ID and enable OpenID Connect. For Naver use PC web. Use development OAuth clients and approved test accounts; never add credentials to Git, logs, frontend variables or screenshots.

For a new social-only user, the first successful OAuth sign-in creates the member; later sign-ins with the same provider account reuse it. To retain an existing email/password account, log in with email and use explicit account linking instead. Accounts are never merged by email. A social-only account uses its original provider and does not have local email/password recovery.

## Optional password reset delivery

Set JG_AUTH_RESET_MAIL_ENABLED=true plus JG_AUTH_RESET_BASE_URL and JG_AUTH_RESET_MAIL_HOST, JG_AUTH_RESET_MAIL_PORT, JG_AUTH_RESET_MAIL_FROM and JG_AUTH_RESET_MAIL_SECURITY. For authenticated SMTP use starttls or tls and also set JG_AUTH_RESET_MAIL_USERNAME and JG_AUTH_RESET_MAIL_PASSWORD. The local (plaintext test) mode accepts loopback IPs only. Use a test mailbox you control; keep real values out of version control. Do not interpret acceptance by the reset endpoint as delivery. Check the mailbox itself and confirm the delivered link expires, works only once and revokes prior sessions.

## Database and review

Flyway V3 adds social identities, V4 adds password reset state, and V5 allows an absent email for social-only members while keeping unique registered email addresses. Use a dedicated development database; do not point this branch at an operational database or share one with an older branch.

The latest team plans govern the release scope. External deployment requires its own HTTPS origin, cookie and provider policy review. Recording, cloud STT, audio uploads and analysis are not part of this change.
