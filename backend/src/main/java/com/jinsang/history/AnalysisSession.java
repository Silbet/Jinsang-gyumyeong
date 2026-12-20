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
    @Column(name = "current_version", nullable = false)
    private int currentVersion;
    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;
    @Column(name = "saved_at")
    private LocalDateTime savedAt;
    @Column(name = "error_code", length = 50)
    private String errorCode;

    protected AnalysisSession() {}

    // D-001 외부 STT 동의와 원본 저장을 끝낸 뒤 신뢰할 수 있는 수신 코드에서만 호출한다.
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
        record.currentVersion = 0;
        return record;
    }

    public Long getId() {
        return id;
    }

    public long getOwnerId() {
        return ownerId;
    }

    public State getStatus() {
        return status;
    }

    public int getCurrentVersion() {
        return currentVersion;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public boolean isOwnedBy(long memberId) {
        return ownerId == memberId;
    }

    public boolean canModifyTranscript() {
        return status == State.STORED || status == State.NEEDS_ROLE || status == State.NEEDS_INFO;
    }

    public boolean canRunInitialStt() {
        return status == State.STORED || status == State.FAILED;
    }

    public void markTranscriptReady(int versionNo) {
        if (versionNo < 1) {
            throw new IllegalArgumentException("Transcript version must be >= 1");
        }
        this.currentVersion = versionNo;
        this.errorCode = null;
        if (this.status == State.FAILED || this.status == State.NEEDS_ROLE) {
            this.status = State.STORED;
        }
    }

    public void recordError(String code) {
        if (code == null || code.isBlank() || code.length() > 50) {
            throw new IllegalArgumentException("Invalid error code");
        }
        this.errorCode = code;
    }

    public enum State {
        RECEIVING, STORED, PROCESSING, NEEDS_ROLE, NEEDS_INFO, COMPLETED, FAILED, LIMIT_REACHED, DELETING
    }
}
