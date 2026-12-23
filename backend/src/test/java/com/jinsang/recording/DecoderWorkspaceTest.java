package com.jinsang.recording;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class DecoderWorkspaceTest {
    @Test
    void onlyOldDecoderFilesAreRemoved(@TempDir Path tmp) throws Exception {
        var root = tmp.resolve("decoder");
        DecoderWorkspace.ensurePrivate(root);
        DecoderWorkspace.ensurePrivate(root);
        var stale = Files.createFile(root.resolve("record-123.bin"));
        var active = Files.createFile(root.resolve("record-456.bin"));
        var other = Files.createFile(root.resolve("record-other.bin"));
        var outside = Files.createFile(tmp.resolve("record-789.bin"));
        for (var file : new Path[]{stale, other, outside})
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minusSeconds(7200)));
        DecoderWorkspace.clean(root, Instant.now().minusSeconds(3600));
        assertThat(stale).doesNotExist();
        assertThat(active).exists();
        assertThat(other).exists();
        assertThat(outside).exists();
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void rejectsSymbolicRoot(@TempDir Path tmp) throws Exception {
        var root = Files.createSymbolicLink(tmp.resolve("link"), tmp);
        assertThatThrownBy(() -> DecoderWorkspace.ensurePrivate(root)).isInstanceOf(java.io.IOException.class);
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void delayedToolReturnsTimeoutInsteadOfBadFormat() throws Exception {
        var process = AudioCheck.start(50, "sleep", "8");
        assertThat(process.child().waitFor(5, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(process::finish).isInstanceOf(RecordFailure.class).hasMessage("AUDIO_CHECK_TIMEOUT");
        var normal = AudioCheck.start(5000, "false");
        assertThat(normal.child().waitFor()).isNotZero();
        normal.finish();
    }
}
