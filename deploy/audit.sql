-- Read-only checks for restored snapshots or live alerting. No customer data is returned.
SELECT COUNT(*) AS failed_migrations FROM flyway_schema_history WHERE success=0;
SELECT COUNT(*) AS manual_external_cleanup FROM external_cleanup WHERE due_ms IS NULL;
SELECT COUNT(*) AS delayed_deletions FROM private_audio_object WHERE asset_id IS NULL AND attempts>=3;
SELECT COUNT(*) AS missing_object_mapping
FROM recorded_audio_blob b LEFT JOIN private_audio_object p ON p.asset_id=b.audio_asset_id
WHERE b.source_bytes IS NULL AND p.asset_id IS NULL;
SELECT COUNT(*) AS stale_jobs FROM record_job
WHERE state IN ('QUEUED','RUNNING') AND changed_at < UTC_TIMESTAMP(3)-INTERVAL 35 MINUTE;
SELECT COUNT(*) AS recordings FROM analysis_session;
SELECT COUNT(*) AS originals FROM recorded_audio_blob;
SELECT COUNT(*) AS messages FROM chat_message;
