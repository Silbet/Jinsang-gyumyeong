package com.jinsang.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ImportedAudioTest {
    private RecordingUpload read(String mime, byte[] bytes) throws Exception {
        return RecordingUpload.read(UUID.randomUUID().toString(), "2026-01-01T00:00:00.000Z",
                new MockMultipartFile("audio", "sample", mime, bytes));
    }

    @Test
    void preservesAdtsAndRejectsTruncatedFrames() throws Exception {
        byte[] aac = new byte[32];
        for (int i : new int[] {0, 16}) {
            aac[i] = (byte) 0xff;
            aac[i + 1] = (byte) 0xf1;
            aac[i + 2] = 0x50;
            aac[i + 4] = 2;
        }
        assertThat(read("audio/aac", aac).bytes()).isEqualTo(aac);
        aac[20] = 3;
        assertThatThrownBy(() -> read("audio/aac", aac)).hasMessage("UNSUPPORTED_AUDIO");
    }

    @Test
    void checksContainerAndPreservesBytes() throws Exception {
        byte[] wav = "RIFF0000WAVEfmt synthetic".getBytes(StandardCharsets.US_ASCII);
        byte[] mp3 = new byte[32];
        mp3[0] = (byte) 0xff;
        mp3[1] = (byte) 0xfb;
        mp3[2] = (byte) 0x90;
        assertThat(read("audio/mpeg", mp3).bytes()).isEqualTo(mp3);
        assertThat(read("audio/wav", wav).bytes()).isEqualTo(wav);
        assertThatThrownBy(() -> read("audio/wav", mp3)).hasMessage("UNSUPPORTED_AUDIO");
        assertThatThrownBy(() -> read("audio/mpeg", wav)).hasMessage("UNSUPPORTED_AUDIO");
        byte[] metadata = "ID3synthetic-invalid-size".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> read("audio/mpeg", metadata)).hasMessage("UNSUPPORTED_AUDIO");
    }
}
