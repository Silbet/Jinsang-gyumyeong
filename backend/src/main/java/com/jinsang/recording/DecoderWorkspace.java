package com.jinsang.recording;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "jg.audio.verify", havingValue = "true")
final class DecoderWorkspace {
    private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"), "jinsang-decoder");
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DecoderWorkspace.class);

    @PostConstruct
    void prepare() throws IOException, InterruptedException {
        for (String tool : new String[]{"ffmpeg", "ffprobe"}) {
            Process probe = new ProcessBuilder(tool, "-version").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!probe.waitFor(5, TimeUnit.SECONDS) || probe.exitValue() != 0)
                    throw new IllegalStateException("Audio verification requires " + tool);
            } finally {
                probe.destroyForcibly();
            }
        }
        ensurePrivate(ROOT);
        sweep();
    }

    static void ensurePrivate(Path root) throws IOException {
        var permissions = PosixFilePermissions.fromString("rwx------");
        boolean posix = root.getFileSystem().supportedFileAttributeViews().contains("posix");
        try {
            if (posix) Files.createDirectory(root, PosixFilePermissions.asFileAttribute(permissions));
            else Files.createDirectory(root);
        } catch (FileAlreadyExistsException existing) {
            // Never change permissions on an existing path.
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || (posix && !Files.getPosixFilePermissions(root, LinkOption.NOFOLLOW_LINKS).equals(permissions))) {
            throw new IOException("Unsafe decoder directory");
        }
        Path probe = Files.createTempFile(root.getParent(), "jg-owner-", ".tmp");
        try {
            if (!Files.getOwner(probe).equals(Files.getOwner(root, LinkOption.NOFOLLOW_LINKS)))
                throw new IOException("Unexpected decoder directory owner");
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    static Path create() throws IOException {
        return Files.createTempFile(ROOT, "record-", ".bin");
    }

    @Scheduled(initialDelay = 600000, fixedDelay = 600000)
    void sweep() throws IOException {
        clean(ROOT, Instant.now().minusSeconds(3600));
    }

    static void clean(Path root, Instant before) throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var entries = Files.newDirectoryStream(root, "record-*.bin")) {
            for (var file : entries) {
                if (!file.getFileName().toString().matches("record-[0-9]+[.]bin")) continue;
                try {
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            && Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(before))
                        Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    log.warn("Decoder cleanup deferred");
                }
            }
        }
    }
}
