package com.jinsang.recording;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

@Component
class PrivateAudioObjects {
    private final S3Client client;
    private final String bucket;
    private final JdbcTemplate db;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PrivateAudioObjects.class);

    @Autowired
    PrivateAudioObjects(JdbcTemplate db, @Value("${jg.audio.bucket:}") String bucket,
                        @Value("${jg.audio.region:}") String region) {
        this(db, bucket, build(bucket, region));
    }

    private static S3Client build(String bucket, String region) {
        if (bucket.isBlank() && region.isBlank()) return null;
        if (!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") || region.isBlank())
            throw new IllegalStateException("Missing audio bucket or region");
        return S3Client.builder().region(Region.of(region)).overrideConfiguration(c -> c
                .apiCallAttemptTimeout(Duration.ofSeconds(15)).apiCallTimeout(Duration.ofSeconds(45))).build();
    }

    PrivateAudioObjects(JdbcTemplate db, String bucket, S3Client client) {
        this.db = db;
        this.bucket = bucket;
        this.client = client;
    }

    @PreDestroy
    void close() { if (client != null) client.close(); }

    record Staged(String key, String digest) {}

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String objectKey(String id) {
        if (!UUID.fromString(id).toString().equals(id)) throw unavailable();
        return "audio/" + id;
    }

    // Register before PUT. If the process exits before attachment, cleanup still owns the orphan.
    boolean enabled() { return client != null; }

    void reserve(String key, long owner, String request) {
        // Caller holds the owner row. Expired claims never make an old object attachable again.
        db.update("""
                UPDATE private_audio_object SET reservation=NULL
                WHERE reservation=UNHEX(SHA2(CONCAT(?, ':', ?),256)) AND retry_at<=UTC_TIMESTAMP(3)
                """, owner, request);
        try {
            db.update("""
                    INSERT INTO private_audio_object(object_key,bucket,retry_at,reservation)
                    VALUES (?,?,UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,UNHEX(SHA2(CONCAT(?, ':', ?),256)))
                    """, key, bucket, owner, request);
        } catch (org.springframework.dao.DuplicateKeyException busy) {
            throw new RecordFailure(409, "RECORD_BUSY");
        }
    }

    void release(String key) {
        db.update("UPDATE private_audio_object SET reservation=NULL WHERE object_key=? AND asset_id IS NULL", key);
    }

    Staged stage(String key, byte[] data) {
        try {
            String digest = hash(data);
            String checksum = java.util.Base64.getEncoder().encodeToString(HexFormat.of().parseHex(digest));
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(objectKey(key))
                    .ifNoneMatch("*").checksumSHA256(checksum).serverSideEncryption(ServerSideEncryption.AES256)
                    .build(), RequestBody.fromInputStream(new java.io.ByteArrayInputStream(data), data.length));
            return new Staged(key, digest);
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    byte[] read(String key, long offset, long length) {
        if (client == null || length < 1 || length > 25L * 1024 * 1024 || offset < 0) throw unavailable();
        if (db.queryForList("""
                SELECT 1 FROM private_audio_object WHERE object_key=? AND bucket=? AND asset_id IS NOT NULL
                """, Integer.class, key, bucket).isEmpty()) throw unavailable();
        String range = "bytes=" + offset + "-" + (offset + length - 1);
        try (var stream = client.getObject(GetObjectRequest.builder().bucket(bucket).key(objectKey(key))
                .range(range).build())) {
            if (stream.response().contentLength() != length || stream.response().contentRange() == null
                    || !stream.response().contentRange().startsWith(range.replace('=', ' ') + "/")) {
                stream.abort();
                throw unavailable();
            }
            byte[] data = new byte[(int) length];
            if (stream.readNBytes(data, 0, data.length) != length) throw unavailable();
            return data;
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        }
    }

    @Scheduled(scheduler = "cleanupScheduler", initialDelay = 60000, fixedDelay = 60000)
    void clean() {
        if (client == null) return;
        var keys = db.queryForList("""
                SELECT object_key FROM private_audio_object
                WHERE bucket=? AND asset_id IS NULL AND retry_at<=UTC_TIMESTAMP(3) ORDER BY retry_at LIMIT 20
                """, String.class, bucket);
        for (String key : keys) {
            if (db.update("""
                    UPDATE private_audio_object SET reservation=NULL,attempts=attempts+1,retry_at=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE
                    WHERE object_key=? AND asset_id IS NULL AND retry_at<=UTC_TIMESTAMP(3)
                    """, key) != 1) continue;
            try {
                String outcome = deleteDetached(key);
                if (db.update("DELETE FROM private_audio_object WHERE object_key=? AND asset_id IS NULL", key) == 1)
                    log.info("Private audio removal acknowledged outcome={}", outcome);
            } catch (RuntimeException ex) {
                log.warn("Private audio removal deferred reason={}", failureReason(ex));
            }
        }
    }

    private String deleteDetached(String key) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey(key)).build());
            return "DELETE_ACCEPTED";
        } catch (S3Exception failure) {
            // A missing bucket, wrong endpoint or generic 404 cannot establish object absence.
            if (failure.statusCode() == 404 && failure.awsErrorDetails() != null
                    && "NoSuchKey".equals(failure.awsErrorDetails().errorCode())) return "KEY_ABSENT";
            throw failure;
        }
    }

    static String failureReason(RuntimeException failure) {
        if (failure instanceof S3Exception service) return "S3_HTTP_" + service.statusCode();
        if (failure instanceof software.amazon.awssdk.core.exception.SdkClientException) return "S3_CLIENT";
        if (failure instanceof org.springframework.dao.DataAccessException) return "DATABASE";
        return "OTHER";
    }

    private static RecordFailure unavailable() { return new RecordFailure(503, "AUDIO_STORAGE_ERROR"); }
}
