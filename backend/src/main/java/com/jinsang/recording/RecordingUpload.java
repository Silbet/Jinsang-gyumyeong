package com.jinsang.recording;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.web.multipart.MultipartFile;

record RecordingUpload(String key, Instant started, String mime, byte[] bytes, String fingerprint) {
    private static final int MAX_BYTES = 25 * 1024 * 1024;

    static RecordingUpload read(String key, String recordedAt, MultipartFile audio) throws IOException {
        if (key == null || !key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || recordedAt == null || recordedAt.length() != 24 || audio == null || audio.isEmpty()) {
            throw new RecordFailure(400, "INVALID_UPLOAD");
        }
        if (audio.getSize() > MAX_BYTES) throw new RecordFailure(413, "AUDIO_TOO_LARGE");
        try {
            Instant started = Instant.parse(recordedAt);
            if (started.isBefore(Instant.parse("2020-01-01T00:00:00Z")) || started.isAfter(Instant.now().plusSeconds(300))
                    || !new DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(started).equals(recordedAt)) {
                throw new RecordFailure(400, "INVALID_RECORDED_AT");
            }
            String mime = audio.getContentType() == null ? ""
                    : audio.getContentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            byte[] bytes = audio.getBytes();
            if (!matchesContainer(mime, bytes)) throw new RecordFailure(415, "UNSUPPORTED_AUDIO");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((recordedAt + "|" + mime + "|").getBytes(StandardCharsets.US_ASCII));
            return new RecordingUpload(key, started, mime, bytes, HexFormat.of().formatHex(digest.digest(bytes)));
        } catch (DateTimeParseException ex) {
            throw new RecordFailure(400, "INVALID_RECORDED_AT");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // 형식 오표기만 거른다. 실제 발화 유무와 디코딩 성공은 전사 결과에서 확인한다.
    private static boolean matchesContainer(String mime, byte[] bytes) {
        if (bytes.length < 16) return false;
        String head = new String(bytes, 0, Math.min(256, bytes.length), StandardCharsets.ISO_8859_1);
        int first = ByteBuffer.wrap(bytes).getInt();
        return switch (mime) {
            case "audio/mp4" -> head.startsWith("ftyp", 4) && first >= 16 && first <= bytes.length;
            case "audio/webm" -> first == 0x1a45dfa3 && head.contains("webm");
            case "audio/ogg" -> head.startsWith("OggS") && bytes[4] == 0
                    && (head.contains("OpusHead") || head.contains("vorbis"));
            default -> false;
        };
    }
}
