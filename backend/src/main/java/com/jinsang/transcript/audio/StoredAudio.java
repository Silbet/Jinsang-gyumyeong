package com.jinsang.transcript.audio;

public record StoredAudio(byte[] bytes, String contentType) {
    public StoredAudio {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Stored audio bytes must not be empty");
        }
        bytes = bytes.clone();
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }
}
