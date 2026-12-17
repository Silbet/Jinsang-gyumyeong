package com.jinsang.history;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "analysis_session")
public class AnalysisSession {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false)
    private long ownerId;
    @Column(name = "upload_request_key", nullable = false, length = 64)
    private String uploadRequestKey;
    @Column(name = "upload_fingerprint", nullable = false, columnDefinition = "char(64)")
    private String uploadFingerprint;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private State status;
    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;
    @Column(name = "saved_at")
    private LocalDateTime savedAt;

    protected AnalysisSession() {}

    // D-001 검토와 원본 저장을 끝낸 뒤 신뢰할 수 있는 수신 코드에서만 호출한다.
    static AnalysisSession storedAfterReview(long ownerId, String requestKey, String sha256,
                                            LocalDateTime recordedAtUtc, LocalDateTime savedAtUtc) {
        if (ownerId <= 0 || requestKey == null || requestKey.isBlank() || requestKey.length() > 64
                || sha256 == null || !sha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid stored record metadata");
        }
        AnalysisSession record = new AnalysisSession();
        record.ownerId = ownerId;
        record.uploadRequestKey = requestKey;
        record.uploadFingerprint = sha256;
        record.recordedAt = Objects.requireNonNull(recordedAtUtc);
        record.savedAt = Objects.requireNonNull(savedAtUtc);
        record.status = State.STORED;
        return record;
    }

    public Long getId() {
        return id;
    }

    private enum State {
        RECEIVING, STORED, PROCESSING, NEEDS_ROLE, NEEDS_INFO, COMPLETED, FAILED, LIMIT_REACHED, DELETING
    }
}
