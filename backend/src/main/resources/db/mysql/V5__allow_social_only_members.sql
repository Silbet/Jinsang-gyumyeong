-- Social-only members have no email address. The unique key still applies to email accounts.
ALTER TABLE app_user MODIFY COLUMN email VARCHAR(254) NULL COMMENT 'Login email for password accounts; null for social-only accounts';
