package com.jinsang.recording;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class PrivateAudioObjects {
    private final Path root;
    private final JdbcTemplate db;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PrivateAudioObjects.class);

    PrivateAudioObjects(JdbcTemplate db, @Value("${jg.audio.object-root:}") String path) {
        this.db = db;
        root = path.isBlank() ? null : Path.of(path);
        if (root != null && (!root.isAbsolute() || !ready())) throw new IllegalStateException("Audio mount unavailable");
    }

    private boolean ready() {
        return root != null && Files.isRegularFile(root.resolve(".jinsang-private"), LinkOption.NOFOLLOW_LINKS);
    }

    record Staged(String key, String digest) {}

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Path resolve(String key) {
        if (!ready() || !UUID.fromString(key).toString().equals(key)) throw unavailable();
        return root.resolve(key);
    }

    // Called before the record transaction, so an interrupted upload remains discoverable.
    Staged stage(byte[] data) {
        if (root == null) return null;
        String key = UUID.randomUUID().toString();
        Path path = resolve(key);
        db.update("INSERT INTO private_audio_object(object_key,retry_at) VALUES (?,UTC_TIMESTAMP(3)+INTERVAL 1 HOUR)", key);
        try {
            Files.write(path, data, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (Files.size(path) != data.length) throw unavailable();
            return new Staged(key, hash(data));
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    byte[] read(String key, long offset, long length) {
        if (length < 1 || length > 25L * 1024 * 1024) throw unavailable();
        try (var file = FileChannel.open(resolve(key), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            file.position(offset);
            var buffer = ByteBuffer.allocate((int) length);
            while (buffer.hasRemaining()) if (file.read(buffer) <= 0) throw unavailable();
            return buffer.array();
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    void clean() {
        if (root == null) return;
        if (!ready()) {
            log.error("Private audio mount unavailable");
            return;
        }
        var keys = db.queryForList("""
                SELECT object_key FROM private_audio_object
                WHERE asset_id IS NULL AND retry_at<=UTC_TIMESTAMP(3) ORDER BY retry_at LIMIT 20
                """, String.class);
        for (String key : keys) {
            if (db.update("""
                    UPDATE private_audio_object SET attempts=attempts+1,retry_at=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE
                    WHERE object_key=? AND asset_id IS NULL AND retry_at<=UTC_TIMESTAMP(3)
                    """, key) != 1) continue;
            try {
                Files.deleteIfExists(resolve(key));
                db.update("DELETE FROM private_audio_object WHERE object_key=? AND asset_id IS NULL", key);
            } catch (IOException | RuntimeException ex) {
                log.warn("Private audio removal deferred");
            }
        }
    }

    private static RecordFailure unavailable() { return new RecordFailure(503, "AUDIO_STORAGE_ERROR"); }
}
