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

    static RecordingUpload read(boolean verify, String key, String recordedAt, MultipartFile audio) throws IOException {
        var upload = read(key, recordedAt, audio);
        if (verify) AudioCheck.verify(upload.bytes(), upload.mime());
        return upload;
    }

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
            mime = switch (mime) {
                case "audio/x-wav" -> "audio/wav";
                case "audio/x-m4a" -> "audio/mp4";
                default -> mime;
            };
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
            case "audio/wav" -> head.startsWith("RIFF") && head.startsWith("WAVE", 8)
                    && hasWaveFormat(bytes);
            case "audio/mpeg" -> mp3Frame(bytes);
            case "audio/aac" -> adtsFrames(bytes);
            case "audio/mp4" -> head.startsWith("ftyp", 4) && first >= 16 && first <= bytes.length;
            case "audio/webm" -> first == 0x1a45dfa3 && head.contains("webm");
            case "audio/ogg" -> head.startsWith("OggS") && bytes[4] == 0
                    && (head.contains("OpusHead") || head.contains("vorbis"));
            default -> false;
        };
    }

    // WebView가 MP4 컨테이너 없이 반환한 AAC는 ADTS 프레임 경계를 검사한다.
    private static boolean adtsFrames(byte[] data) {
        int pos = 0;
        while (pos < data.length) {
            if (data.length - pos < 7 || (data[pos] & 0xff) != 0xff || (data[pos + 1] & 0xf6) != 0xf0
                    || ((data[pos + 2] >> 2) & 15) > 12) return false;
            int header = (data[pos + 1] & 1) == 1 ? 7 : 9;
            int length = ((data[pos + 3] & 3) << 11) | ((data[pos + 4] & 255) << 3)
                    | ((data[pos + 5] & 255) >> 5);
            if (length <= header || length > data.length - pos) return false;
            pos += length;
        }
        return true;
    }

    private static boolean hasWaveFormat(byte[] data) {
        ByteBuffer chunks = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int pos = 12; pos <= data.length - 8;) {
            if (chunks.getInt(pos) == 0x20746d66) return true; // "fmt "
            long size = Integer.toUnsignedLong(chunks.getInt(pos + 4));
            long next = pos + 8L + size + (size & 1);
            if (next > data.length) return false;
            pos = (int) next;
        }
        return false;
    }

    // ID3v2 메타데이터가 있으면 건너뛰고 MPEG Layer III 프레임 헤더를 확인한다.
    private static boolean mp3Frame(byte[] data) {
        int offset = 0;
        if (data[0] == 'I' && data[1] == 'D' && data[2] == '3') {
            for (int i = 6; i < 10; i++) {
                if (data[i] < 0) return false;
                offset = (offset << 7) | data[i];
            }
            offset += 10;
            if (data[3] == 4 && (data[5] & 0x10) != 0) offset += 10;
            while (offset < data.length && data[offset] == 0) offset++;
        }
        if (offset > data.length - 4) return false;
        int header = ByteBuffer.wrap(data, offset, 4).getInt();
        return (header & 0xffe60000) == 0xffe20000 && (header & 0x180000) != 0x080000
                && (header & 0xf000) != 0xf000 && (header & 0x0c00) != 0x0c00;
    }
}
