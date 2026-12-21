-- New jobs are given one persisted generation and deadline. Do not invent these for old active jobs.
ALTER TABLE analysis_session
  ADD COLUMN job_token CHAR(36) NULL,
  ADD COLUMN job_deadline DATETIME(3) NULL,
  ADD CONSTRAINT ck_session_job_lease_pair CHECK ((job_token IS NULL AND job_deadline IS NULL)
      OR (job_token IS NOT NULL AND job_deadline IS NOT NULL AND (status IN ('TRANSCRIBING','PROCESSING'))));
