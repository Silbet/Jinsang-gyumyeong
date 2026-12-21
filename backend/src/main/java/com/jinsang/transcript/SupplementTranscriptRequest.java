package com.jinsang.transcript;

import com.jinsang.transcript.ReviewTranscriptRequest.TurnInput;
import java.util.List;

public record SupplementTranscriptRequest(
        Integer baseVersion,
        Speaker employeeSpeaker,
        Speaker userSpeaker,
        String contextRedacted,
        List<TurnInput> turns
) {
    ReviewTranscriptRequest toReviewRequest() {
        return new ReviewTranscriptRequest(employeeSpeaker, userSpeaker, contextRedacted, turns);
    }
}
