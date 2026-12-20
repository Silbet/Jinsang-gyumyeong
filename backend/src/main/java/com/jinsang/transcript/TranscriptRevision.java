package com.jinsang.transcript;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "transcript_revision")
public class TranscriptRevision {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", nullable = false)
    private long sessionId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "user_speaker", length = 8)
    private Speaker userSpeaker;

    @Enumerated(EnumType.STRING)
    @Column(name = "employee_speaker", length = 8)
    private Speaker employeeSpeaker;

    @Column(name = "context_redacted", columnDefinition = "text")
    private String contextRedacted;

    @Enumerated(EnumType.STRING)
    @Column(name = "mask_state", nullable = false, length = 16)
    private MaskState maskState;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected TranscriptRevision() {}

    public static TranscriptRevision initialPending(long sessionId, int versionNo, LocalDateTime createdAtUtc) {
        if (sessionId <= 0 || versionNo < 1) {
            throw new IllegalArgumentException("Invalid transcript revision keys");
        }
        TranscriptRevision revision = new TranscriptRevision();
        revision.sessionId = sessionId;
        revision.versionNo = versionNo;
        revision.maskState = MaskState.PENDING;
        revision.createdAt = Objects.requireNonNull(createdAtUtc, "createdAtUtc");
        return revision;
    }

    public void assignRoles(Speaker employeeSpeaker, Speaker userSpeaker) {
        validateRoleSpeakers(employeeSpeaker, userSpeaker);
        this.employeeSpeaker = employeeSpeaker;
        this.userSpeaker = userSpeaker;
    }

    public void confirmReview(Speaker employeeSpeaker, Speaker userSpeaker,
                              String contextRedacted, LocalDateTime confirmedAtUtc) {
        validateRoleSpeakers(employeeSpeaker, userSpeaker);
        this.employeeSpeaker = employeeSpeaker;
        this.userSpeaker = userSpeaker;
        this.contextRedacted = normalizeContext(contextRedacted);
        this.maskState = MaskState.REVIEWED;
        this.confirmedAt = Objects.requireNonNull(confirmedAtUtc, "confirmedAtUtc");
    }

    private static void validateRoleSpeakers(Speaker employeeSpeaker, Speaker userSpeaker) {
        if (employeeSpeaker == null || !employeeSpeaker.isAssignedRoleSpeaker()) {
            throw new IllegalArgumentException("employeeSpeaker must be A or B");
        }
        if (userSpeaker == null || !userSpeaker.isAssignedRoleSpeaker()) {
            throw new IllegalArgumentException("userSpeaker must be A or B");
        }
    }

    private static String normalizeContext(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public Long getId() {
        return id;
    }

    public long getSessionId() {
        return sessionId;
    }

    public int getVersionNo() {
        return versionNo;
    }

    public Speaker getUserSpeaker() {
        return userSpeaker;
    }

    public Speaker getEmployeeSpeaker() {
        return employeeSpeaker;
    }

    public Speaker getCustomerSpeaker() {
        return employeeSpeaker == null ? null : employeeSpeaker.opposite();
    }

    public String getContextRedacted() {
        return contextRedacted;
    }

    public MaskState getMaskState() {
        return maskState;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
