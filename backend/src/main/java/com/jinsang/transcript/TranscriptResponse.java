package com.jinsang.transcript;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record TranscriptResponse(
        long recordId,
        long revisionId,
        int versionNo,
        String sessionStatus,
        Speaker employeeSpeaker,
        Speaker customerSpeaker,
        Speaker userSpeaker,
        MaskState maskState,
        String contextRedacted,
        LocalDateTime confirmedAt,
        List<UtteranceView> utterances
) {
    public record UtteranceView(
            long id,
            int seqNo,
            Speaker speaker,
            String redactedText,
            UtteranceOrigin origin,
            ReviewStatus reviewStatus,
            MaskMode maskMode,
            Integer startMs,
            Integer endMs,
            BigDecimal confidence
    ) {
        public static UtteranceView from(Utterance utterance) {
            return new UtteranceView(
                    utterance.getId(),
                    utterance.getSeqNo(),
                    utterance.getSpeaker(),
                    utterance.getRedactedText(),
                    utterance.getOrigin(),
                    utterance.getReviewStatus(),
                    utterance.getMaskMode(),
                    utterance.getStartMs(),
                    utterance.getEndMs(),
                    utterance.getConfidence());
        }
    }

    public static TranscriptResponse from(long recordId, String sessionStatus,
                                          TranscriptRevision revision, List<Utterance> utterances) {
        return new TranscriptResponse(
                recordId,
                revision.getId(),
                revision.getVersionNo(),
                sessionStatus,
                revision.getEmployeeSpeaker(),
                revision.getCustomerSpeaker(),
                revision.getUserSpeaker(),
                revision.getMaskState(),
                revision.getContextRedacted(),
                revision.getConfirmedAt(),
                utterances.stream().map(UtteranceView::from).toList());
    }
}
