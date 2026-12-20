package com.jinsang.transcript;

import java.math.BigDecimal;
import java.util.List;

public record ReviewTranscriptRequest(
        Speaker employeeSpeaker,
        Speaker userSpeaker,
        String contextRedacted,
        List<TurnInput> turns
) {
    public record TurnInput(
            Speaker speaker,
            String redactedText,
            UtteranceOrigin origin,
            MaskMode maskMode,
            Integer startMs,
            Integer endMs,
            BigDecimal confidence
    ) {}
}
