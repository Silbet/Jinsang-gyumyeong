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

    @Test
    void acceptsLateWaveFormatAndPaddedMp3WithoutScanningInsideMetadata() throws Exception {
        var wav = java.nio.ByteBuffer.allocate(360).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF0000WAVEJUNK".getBytes(StandardCharsets.US_ASCII)).putInt(301);
        wav.position(100).put("fmt ".getBytes(StandardCharsets.US_ASCII));
        assertThatThrownBy(() -> read("audio/x-wav", wav.array())).hasMessage("UNSUPPORTED_AUDIO");
        wav.position(322).put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        assertThat(read("audio/x-wav", wav.array()).mime()).isEqualTo("audio/wav");
        wav.putInt(16, -1);
        assertThatThrownBy(() -> read("audio/wav", wav.array())).hasMessage("UNSUPPORTED_AUDIO");

        var mp3 = java.nio.ByteBuffer.allocate(40);
        mp3.put("ID3".getBytes(StandardCharsets.US_ASCII)).put((byte) 4);
        assertThatThrownBy(() -> read("audio/mpeg", mp3.array())).hasMessage("UNSUPPORTED_AUDIO");
        mp3.putInt(28, 0xfffb9000);
        assertThat(read("audio/mpeg", mp3.array()).bytes()).isEqualTo(mp3.array());
        var mp4 = java.nio.ByteBuffer.allocate(24).putInt(24).putInt(0x66747970);
        assertThat(read("audio/x-m4a", mp4.array()).mime()).isEqualTo("audio/mp4");
    }
}
