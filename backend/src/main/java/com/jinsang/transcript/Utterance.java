package com.jinsang.transcript;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

@Entity
@Table(name = "utterance")
public class Utterance {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal ONE = BigDecimal.ONE;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "revision_id", nullable = false)
    private long revisionId;

    @Column(name = "seq_no", nullable = false)
    private int seqNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "speaker", nullable = false, length = 8)
    private Speaker speaker;

    @Column(name = "redacted_text", nullable = false, columnDefinition = "text")
    private String redactedText;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 16)
    private UtteranceOrigin origin;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", nullable = false, length = 16)
    private ReviewStatus reviewStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "mask_mode", nullable = false, length = 16)
    private MaskMode maskMode;

    @Column(name = "start_ms")
    private Integer startMs;

    @Column(name = "end_ms")
    private Integer endMs;

    @Column(name = "confidence", precision = 5, scale = 4)
    private BigDecimal confidence;

    protected Utterance() {}

    public static Utterance of(long revisionId, int seqNo, Speaker speaker, String redactedText,
                               UtteranceOrigin origin, ReviewStatus reviewStatus, MaskMode maskMode,
                               Integer startMs, Integer endMs, BigDecimal confidence) {
        if (revisionId <= 0 || seqNo < 1) {
            throw new IllegalArgumentException("Invalid utterance revisionId or seqNo");
        }
        Objects.requireNonNull(speaker, "speaker");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(reviewStatus, "reviewStatus");
        Objects.requireNonNull(maskMode, "maskMode");
        if (redactedText == null || redactedText.isBlank()) {
            throw new IllegalArgumentException("redactedText must not be blank");
        }
        validateTiming(origin, startMs, endMs, confidence);

        Utterance utterance = new Utterance();
        utterance.revisionId = revisionId;
        utterance.seqNo = seqNo;
        utterance.speaker = speaker;
        utterance.redactedText = redactedText.trim();
        utterance.origin = origin;
        utterance.reviewStatus = reviewStatus;
        utterance.maskMode = maskMode;
        utterance.startMs = startMs;
        utterance.endMs = endMs;
        utterance.confidence = normalizeConfidence(confidence);
        return utterance;
    }

    private static void validateTiming(UtteranceOrigin origin, Integer startMs, Integer endMs, BigDecimal confidence) {
        if ((startMs == null) != (endMs == null)) {
            throw new IllegalArgumentException("startMs and endMs must both be null or non-null");
        }
        if (startMs != null && (startMs < 0 || endMs < startMs)) {
            throw new IllegalArgumentException("Invalid utterance timing range");
        }
        if (origin == UtteranceOrigin.MANUAL && (startMs != null || endMs != null || confidence != null)) {
            throw new IllegalArgumentException("MANUAL utterance must not carry timing or confidence");
        }
        if (confidence != null && (confidence.compareTo(ZERO) < 0 || confidence.compareTo(ONE) > 0)) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
    }

    private static BigDecimal normalizeConfidence(BigDecimal confidence) {
        return confidence == null ? null : confidence.setScale(4, RoundingMode.HALF_UP);
    }

    public Long getId() {
        return id;
    }

    public long getRevisionId() {
        return revisionId;
    }

    public int getSeqNo() {
        return seqNo;
    }

    public Speaker getSpeaker() {
        return speaker;
    }

    public String getRedactedText() {
        return redactedText;
    }

    public UtteranceOrigin getOrigin() {
        return origin;
    }

    public ReviewStatus getReviewStatus() {
        return reviewStatus;
    }

    public MaskMode getMaskMode() {
        return maskMode;
    }

    public Integer getStartMs() {
        return startMs;
    }

    public Integer getEndMs() {
        return endMs;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }
}
