package com.jinsang.transcript.stt;

import java.util.List;

public record SttTranscription(
        String externalTranscriptId,
        List<SttUtterance> utterances
) {}
