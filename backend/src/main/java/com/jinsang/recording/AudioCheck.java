package com.jinsang.recording;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Optional server-side decoding before storage. Never use a supplied file name or URL. */
final class AudioCheck {
    private static final Semaphore DECODERS = new Semaphore(2);

    // 8 kHz mono PCM16. Allow two recorder ticks and codec padding only for compressed formats.
    static int byteLimit(String mime) {
        return 600 * 16000 + ("audio/wav".equals(mime) ? 0 : 8000);
    }

    static void verify(byte[] bytes, String mime) {
        if (!DECODERS.tryAcquire()) throw new RecordFailure(503, "AUDIO_CHECK_UNAVAILABLE");
        Path file = null;
        try {
            String format = switch (mime) {
                case "audio/mpeg" -> "mp3";
                case "audio/mp4" -> "mov";
                case "audio/webm" -> "matroska";
                case "audio/wav" -> "wav";
                case "audio/aac" -> "aac";
                case "audio/ogg" -> "ogg";
                default -> throw invalid();
            };
            file = DecoderWorkspace.create();
            Files.write(file, bytes);
            var probe = start(20_000, "ffprobe", "-v", "error", "-protocol_whitelist", "file",
                    "-f", format, "-show_entries", "stream=codec_type", "-of", "csv=p=0", file.toString());
            try (var in = probe.child().getInputStream()) {
                String tracks = new String(in.readNBytes(128), java.nio.charset.StandardCharsets.US_ASCII).strip();
                if (!tracks.equals("audio") || probe.child().waitFor() != 0) throw invalid();
            } finally {
                probe.finish();
            }
            var decode = start(20_000, "ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist", "file",
                    "-threads", "1", "-f", format, "-i", file.toString(), "-map", "0:a:0", "-ac", "1",
                    "-ar", "8000", "-f", "s16le", "pipe:1");
            try (var in = decode.child().getInputStream()) {
                byte[] chunk = new byte[16384];
                int total = 0;
                boolean signal = false;
                for (int n; (n = in.read(chunk)) != -1;) {
                    total += n;
                    if (total > byteLimit(mime)) throw new RecordFailure(415, "AUDIO_TOO_LONG");
                    for (int i = 0; !signal && i < n; i++) signal = chunk[i] != 0;
                }
                if (decode.child().waitFor() != 0 || !signal) throw invalid();
            } finally {
                decode.finish();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RecordFailure(503, "AUDIO_CHECK_UNAVAILABLE");
        } catch (IOException ex) {
            throw new RecordFailure(503, "AUDIO_CHECK_UNAVAILABLE");
        } finally {
            DECODERS.release();
            if (file != null) {
                try { Files.deleteIfExists(file); }
                catch (IOException ex) { org.slf4j.LoggerFactory.getLogger(AudioCheck.class).warn("Decoder cleanup deferred"); }
            }
        }
    }

    private static RecordFailure invalid() {
        return new RecordFailure(415, "UNSUPPORTED_AUDIO");
    }

    static final class TimedProcess {
        private final Process child;
        private boolean timedOut;

        TimedProcess(Process child, long timeoutMs) {
            this.child = child;
            CompletableFuture.delayedExecutor(timeoutMs, TimeUnit.MILLISECONDS).execute(this::expire);
        }

        Process child() { return child; }

        private synchronized void expire() {
            if (child.isAlive()) {
                timedOut = true;
                child.destroyForcibly();
            }
        }

        synchronized void finish() {
            if (child.isAlive()) child.destroyForcibly();
            if (timedOut) throw new RecordFailure(503, "AUDIO_CHECK_TIMEOUT");
        }
    }

    static TimedProcess start(long timeoutMs, String... command) throws IOException {
        Process child = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        return new TimedProcess(child, timeoutMs);
    }
}
