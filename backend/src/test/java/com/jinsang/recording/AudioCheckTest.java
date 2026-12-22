package com.jinsang.recording;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class AudioCheckTest {
    @Test
    void toleratesEncoderPaddingButNotAnExtraSecond() {
        assertThat(AudioCheck.byteLimit("audio/wav")).isEqualTo(9600000);
        for (String mime : new String[]{"audio/mp4", "audio/aac", "audio/mpeg", "audio/webm", "audio/ogg"}) {
            assertThat(AudioCheck.byteLimit(mime)).isBetween(9603072, 9608000);
            assertThat(AudioCheck.byteLimit(mime)).isLessThan(601 * 16000);
        }
    }
}
