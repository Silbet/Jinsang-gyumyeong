package com.jinsang.recording;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

class PrivateAudioObjectsTest {
    @Test
    void checksMountAndReadsExactRanges(@TempDir Path dir) throws Exception {
        var db = mock(JdbcTemplate.class);
        assertThatThrownBy(() -> new PrivateAudioObjects(db, dir.toString())).isInstanceOf(IllegalStateException.class);
        Path marker = Files.createFile(dir.resolve(".jinsang-private"));
        var objects = new PrivateAudioObjects(db, dir.toString());
        var audio = new byte[] {1, 2, 3, 4};
        var staged = objects.stage(audio);
        assertThat(objects.read(staged.key(), 1, 2)).containsExactly(2, 3);
        assertThatThrownBy(() -> objects.read(staged.key(), 2, 3)).isInstanceOf(RecordFailure.class);
        Files.delete(marker);
        assertThatThrownBy(() -> objects.read(staged.key(), 0, 1)).isInstanceOf(RecordFailure.class);
    }
}
