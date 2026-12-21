package com.jinsang.transcript;

import com.jinsang.history.AnalysisSession;
import com.jinsang.history.AnalysisSession.State;
import com.jinsang.history.AnalysisSessionRepository;
import com.jinsang.transcript.ReviewTranscriptRequest.TurnInput;
import com.jinsang.transcript.audio.AudioStorage;
import com.jinsang.transcript.audio.StoredAudio;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttException;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import com.jinsang.work.RecordJobLease;
import com.jinsang.work.RecordJobLease.Claim;
import com.jinsang.work.RecordJobLease.Phase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TranscriptService {
    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private final AnalysisSessionRepository sessionRepository;
    private final TranscriptRevisionRepository revisionRepository;
    private final UtteranceRepository utteranceRepository;
    private final AudioStorage audioStorage;
    private final SttClient sttClient;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final RecordJobLease leases;

    @Autowired
    public TranscriptService(AnalysisSessionRepository sessionRepository,
                             TranscriptRevisionRepository revisionRepository,
                             UtteranceRepository utteranceRepository,
                             AudioStorage audioStorage,
                             SttClient sttClient,
                             PlatformTransactionManager transactionManager,
                             RecordJobLease leases) {
        this(sessionRepository, revisionRepository, utteranceRepository,
                audioStorage, sttClient, transactionManager, Clock.systemUTC(), leases);
    }

    TranscriptService(AnalysisSessionRepository sessionRepository,
                      TranscriptRevisionRepository revisionRepository,
                      UtteranceRepository utteranceRepository,
                      AudioStorage audioStorage,
                      SttClient sttClient,
                      PlatformTransactionManager transactionManager,
                      Clock clock, RecordJobLease leases) {
        this.sessionRepository = Objects.requireNonNull(sessionRepository);
        this.revisionRepository = Objects.requireNonNull(revisionRepository);
        this.utteranceRepository = Objects.requireNonNull(utteranceRepository);
        this.audioStorage = Objects.requireNonNull(audioStorage);
        this.sttClient = Objects.requireNonNull(sttClient);
        this.transactionTemplate = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.clock = Objects.requireNonNull(clock);
        this.leases = Objects.requireNonNull(leases);
    }

    public record TranscribeOutcome(boolean created, TranscriptResponse transcript) {}

    public record SupplementOutcome(boolean created, TranscriptResponse transcript) {}

    /**
     * 최초 STT 전사 작업을 원자적으로 선점하고, 저장된 원본 음성을 외부 STT로 전사한다.
     * 이미 초기 대본이 생성된 기록은 재전사하지 않고 기존 대본을 반환하며,
     * DB 저장 성공·실패 경로 모두에서 외부 전사 삭제를 시도한다.
     */
    public TranscribeOutcome transcribeAndStore(long ownerId, long recordId) {
        Claim claim = transactionTemplate.execute(status -> {
            leases.recover(ownerId, recordId);
            return leases.start(ownerId, recordId, Phase.TRANSCRIPTION);
        });
        if (claim == null) {
            return handleUnclaimedTranscription(ownerId, recordId);
        }

        StoredAudio storedAudio;
        try {
            storedAudio = audioStorage.loadOriginalAudio(recordId)
                    .orElseThrow(() -> new TranscriptDomainException(
                            HttpStatus.NOT_FOUND, "AUDIO_NOT_FOUND", "Original audio not found"));
        } catch (TranscriptDomainException ex) {
            markSttFailedBestEffort(claim, ex.code());
            throw ex;
        } catch (RuntimeException ex) {
            markSttFailedBestEffort(claim, "AUDIO_STORAGE_ERROR");
            throw ex;
        }

        SttTranscription transcription;
        try {
            if (!leases.canStartProvider(claim)) throw expired();
            transcription = sttClient.transcribe(storedAudio.bytes(), storedAudio.contentType());
        } catch (TranscriptDomainException ex) {
            markSttFailedBestEffort(claim, ex.code());
            throw ex;
        } catch (SttException ex) {
            markSttFailedBestEffort(claim, ex.errorCode().name());
            throw ex;
        } catch (RuntimeException ex) {
            markSttFailedBestEffort(claim, "STT_UNEXPECTED_ERROR");
            throw ex;
        }

        try {
            TranscriptResponse saved = transactionTemplate.execute(
                    status -> persistSttResult(claim, transcription));
            return new TranscribeOutcome(true, saved);
        } catch (RuntimeException ex) {
            markSttFailedBestEffort(claim, "TRANSCRIPT_SAVE_FAILED");
            throw ex;
        } finally {
            sttClient.deleteExternalTranscript(transcription.externalTranscriptId());
        }
    }

    @Transactional(readOnly = true)
    public TranscriptResponse getLatestTranscript(long ownerId, long recordId) {
        AnalysisSession session = requireOwnedSession(ownerId, recordId);
        TranscriptRevision revision = requireLatestRevision(session.getId());
        List<Utterance> utterances = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(revision.getId());
        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, utterances);
    }

    @Transactional
    public TranscriptResponse assignRoles(long ownerId, long recordId, AssignRolesRequest request) {
        if (request == null || request.employeeSpeaker() == null || request.userSpeaker() == null) {
            throw new TranscriptDomainException(
                    HttpStatus.BAD_REQUEST, "INVALID_ROLE_MAPPING", "employeeSpeaker and userSpeaker are required");
        }
        if (!request.employeeSpeaker().isAssignedRoleSpeaker() || !request.userSpeaker().isAssignedRoleSpeaker()) {
            throw new TranscriptDomainException(
                    HttpStatus.BAD_REQUEST, "INVALID_ROLE_MAPPING", "Roles must be assigned to speaker A or B");
        }

        AnalysisSession session = sessionRepository.lockOwned(recordId, ownerId)
                .filter(s -> s.getStatus() != State.DELETING)
                .orElseThrow(() -> new TranscriptDomainException(HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "No record"));
        requireInitialReviewState(session);
        TranscriptRevision revision = requireLatestRevision(session.getId());
        if (revision.getMaskState() == MaskState.REVIEWED) throw lockedReview();
        revision.assignRoles(request.employeeSpeaker(), request.userSpeaker());
        revisionRepository.save(revision);
        List<Utterance> utterances = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(revision.getId());
        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, utterances);
    }

    @Transactional
    public TranscriptResponse confirmReview(long ownerId, long recordId, ReviewTranscriptRequest request) {
        validateReviewRequest(request);

        AnalysisSession session = sessionRepository.lockOwned(recordId, ownerId)
                .filter(s -> s.getStatus() != State.DELETING)
                .orElseThrow(() -> new TranscriptDomainException(HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "No record"));
        requireInitialReviewState(session);
        TranscriptRevision revision = requireLatestRevision(session.getId());

        List<Utterance> updated = buildConfirmedUtterances(revision.getId(), request.turns());
        if (revision.getMaskState() == MaskState.REVIEWED) {
            var saved = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(revision.getId());
            if (!matchesReviewedRevision(revision, saved, request, updated)) {
                throw lockedReview();
            }
            return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, saved);
        }
        utteranceRepository.deleteByRevisionId(revision.getId());
        utteranceRepository.flush();
        List<Utterance> savedUtterances = utteranceRepository.saveAll(updated);
        revision.confirmReview(
                request.employeeSpeaker(),
                request.userSpeaker(),
                request.contextRedacted(),
                utcNow());
        revisionRepository.save(revision);
        session.markPendingReview(revision.getVersionNo());
        sessionRepository.save(session);

        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, savedUtterances);
    }

    /**
     * 판단 유보(NEEDS_INFO) 상태의 기록에 대해 기준 버전과 요청 ID·지문을 검증한 뒤 새 보완 버전(최대 2회, v2~v3)을 생성한다.
     * 같은 요청 ID·내용의 재전송은 기존 보완본을 반환하고, 지나간 버전이나 충돌 요청은 새 버전을 만들지 않고 거절한다.
     */
    @Transactional
    public SupplementOutcome createSupplement(long ownerId, long recordId, String requestKey,
                                              SupplementTranscriptRequest request) {
        if (requestKey == null || !requestKey.matches(UUID_V4)
                || request == null || request.baseVersion() == null
                || request.baseVersion() < 1 || request.baseVersion() > 3) {
            throw new TranscriptDomainException(
                    HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Valid Idempotency-Key and baseVersion are required");
        }
        ReviewTranscriptRequest reviewRequest = request.toReviewRequest();
        validateReviewRequest(reviewRequest);
        List<Utterance> validated = buildConfirmedUtterances(1L, reviewRequest.turns());
        String fingerprint = supplementFingerprint(request.baseVersion(), reviewRequest, validated);

        AnalysisSession session = sessionRepository.lockOwned(recordId, ownerId)
                .filter(s -> s.getStatus() != State.DELETING && s.getStatus() != State.RECEIVING)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "No record"));

        Optional<TranscriptRevision> replayed = revisionRepository.findBySessionIdAndRequestKey(
                session.getId(), requestKey);
        if (replayed.isPresent()) {
            TranscriptRevision existing = replayed.get();
            if (Objects.equals(existing.getBaseVersion(), request.baseVersion())
                    && Objects.equals(existing.getRequestFingerprint(), fingerprint)) {
                List<Utterance> saved = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(existing.getId());
                return new SupplementOutcome(false,
                        TranscriptResponse.from(session.getId(), session.getStatus().name(), existing, saved));
            }
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_CONFLICT", "Supplement request key conflicts with another payload");
        }
        if (session.getStatus() == State.LIMIT_REACHED) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_LIMIT_REACHED", "Supplement limit reached");
        }
        if ((session.getStatus() == State.NEEDS_INFO
                || (session.getStatus() == State.PENDING_REVIEW && session.getCurrentVersion() >= 2))
                && request.baseVersion() != session.getCurrentVersion()) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_VERSION_MISMATCH", "Supplement baseVersion does not match current");
        }
        if (session.getStatus() != State.NEEDS_INFO) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_NOT_ALLOWED", "Supplement is only allowed when NEEDS_INFO");
        }
        int nextVersion = request.baseVersion() + 1;
        if (nextVersion < 2 || nextVersion > 3) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_LIMIT_REACHED", "Supplement limit reached");
        }
        TranscriptRevision baseRevision = revisionRepository.findBySessionIdAndVersionNo(
                        session.getId(), request.baseVersion())
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "TRANSCRIPT_NOT_FOUND", "Transcript not found"));
        if (baseRevision.getMaskState() != MaskState.REVIEWED) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "REVIEW_REQUIRED", "Base review must be confirmed before supplement");
        }

        LocalDateTime now = utcNow();
        TranscriptRevision revision = revisionRepository.save(TranscriptRevision.supplementReviewed(
                session.getId(),
                nextVersion,
                request.baseVersion(),
                requestKey,
                fingerprint,
                request.employeeSpeaker(),
                request.userSpeaker(),
                request.contextRedacted(),
                now));
        List<Utterance> updated = buildConfirmedUtterances(revision.getId(), reviewRequest.turns());
        List<Utterance> savedUtterances = utteranceRepository.saveAll(updated);
        session.markPendingReview(nextVersion);
        sessionRepository.save(session);

        return new SupplementOutcome(true,
                TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, savedUtterances));
    }

    private static String supplementFingerprint(int baseVersion, ReviewTranscriptRequest request,
                                                List<Utterance> utterances) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String context = request.contextRedacted() == null ? "" : request.contextRedacted().trim();
            addField(digest, Integer.toString(baseVersion));
            addField(digest, request.employeeSpeaker().name());
            addField(digest, request.userSpeaker().name());
            addField(digest, context);
            addField(digest, Integer.toString(utterances.size()));
            for (Utterance u : utterances) {
                addField(digest, u.getSpeaker().name());
                addField(digest, u.getRedactedText());
                addField(digest, u.getOrigin().name());
                addField(digest, u.getMaskMode().name());
                addField(digest, u.getStartMs() == null ? "" : u.getStartMs().toString());
                addField(digest, u.getEndMs() == null ? "" : u.getEndMs().toString());
                addField(digest, u.getConfidence() == null ? "" : u.getConfidence().stripTrailingZeros().toPlainString());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void addField(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update((bytes.length + ":").getBytes(StandardCharsets.US_ASCII));
        digest.update(bytes);
        digest.update((byte) '\n');
    }

    private List<Utterance> buildConfirmedUtterances(long revisionId, List<TurnInput> turns) {
        List<Utterance> updated = new ArrayList<>(turns.size());
        int seqNo = 1;
        for (TurnInput turn : turns) {
            UtteranceOrigin origin = turn.origin() == null ? UtteranceOrigin.CORRECTED : turn.origin();
            MaskMode maskMode = turn.maskMode() == null ? MaskMode.NONE : turn.maskMode();
            if (maskMode == MaskMode.AUTO || maskMode == MaskMode.ADJUSTED) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_MASK_MODE", "Only manual masking (NONE or MANUAL) is allowed");
            }
            try {
                updated.add(Utterance.of(
                        revisionId,
                        seqNo++,
                        turn.speaker(),
                        turn.redactedText(),
                        origin,
                        ReviewStatus.CONFIRMED,
                        maskMode,
                        turn.startMs(),
                        turn.endMs(),
                        turn.confidence()));
            } catch (IllegalArgumentException ex) {
                throw new TranscriptDomainException(HttpStatus.BAD_REQUEST, "INVALID_UTTERANCE", ex.getMessage());
            }
        }
        if (updated.stream().map(Utterance::getSpeaker).distinct().count() != 2) {
            throw new TranscriptDomainException(HttpStatus.BAD_REQUEST, "BOTH_SPEAKERS_REQUIRED", "Check speakers");
        }
        return updated;
    }

    private static boolean matchesReviewedRevision(TranscriptRevision revision, List<Utterance> saved,
                                                   ReviewTranscriptRequest request, List<Utterance> candidate) {
        String context = request.contextRedacted() == null ? "" : request.contextRedacted().trim();
        return revision.getEmployeeSpeaker() == request.employeeSpeaker()
                && revision.getUserSpeaker() == request.userSpeaker()
                && Objects.equals(revision.getContextRedacted(), context.isEmpty() ? null : context)
                && saved.stream().map(TranscriptService::content).toList()
                        .equals(candidate.stream().map(TranscriptService::content).toList());
    }

    private TranscribeOutcome handleUnclaimedTranscription(long ownerId, long recordId) {
        return transactionTemplate.execute(status -> {
            AnalysisSession session = requireOwnedSession(ownerId, recordId);
            if (session.getStatus() == State.TRANSCRIBING) {
                throw new TranscriptDomainException(
                        HttpStatus.CONFLICT, "STT_IN_PROGRESS", "Transcription is already in progress");
            }
            if (session.getCurrentVersion() >= 1) {
                TranscriptRevision existing = requireLatestRevision(session.getId());
                List<Utterance> utterances = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(existing.getId());
                return new TranscribeOutcome(
                        false,
                        TranscriptResponse.from(session.getId(), session.getStatus().name(), existing, utterances));
            }
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "INVALID_RECORD_STATE", "Record cannot run STT in current state");
        });
    }

    private TranscriptResponse persistSttResult(Claim claim, SttTranscription transcription) {
        requireOwnedSession(claim.owner(), claim.id());
        if (!leases.lockCurrent(claim)) throw expired();

        TranscriptRevision revision = revisionRepository.save(
                TranscriptRevision.initialPending(claim.id(), 1, utcNow()));

        List<Utterance> utterances = new ArrayList<>(transcription.utterances().size());
        int seqNo = 1;
        for (SttUtterance item : transcription.utterances()) {
            utterances.add(Utterance.of(
                    revision.getId(),
                    seqNo++,
                    item.speaker(),
                    item.text(),
                    UtteranceOrigin.STT,
                    ReviewStatus.UNREVIEWED,
                    MaskMode.NONE,
                    item.startMs(),
                    item.endMs(),
                    item.confidence()));
        }
        List<Utterance> savedUtterances = utteranceRepository.saveAll(utterances);
        utteranceRepository.flush();
        if (!leases.publish(claim, State.PENDING_REVIEW.name())) throw expired();

        return TranscriptResponse.from(claim.id(), State.PENDING_REVIEW.name(), revision, savedUtterances);
    }

    private void markSttFailedBestEffort(Claim claim, String errorCode) {
        try {
            leases.fail(claim, errorCode);
        } catch (RuntimeException ignored) {
            // 최초 예외를 보존한다.
        }
    }

    private static TranscriptDomainException expired() {
        return new TranscriptDomainException(HttpStatus.CONFLICT, "STT_JOB_EXPIRED", "Record job expired");
    }

    private static TranscriptDomainException lockedReview() {
        return new TranscriptDomainException(HttpStatus.CONFLICT, "TRANSCRIPT_LOCKED", "Review already confirmed");
    }

    private static TurnInput content(Utterance turn) {
        return new TurnInput(turn.getSpeaker(), turn.getRedactedText(), turn.getOrigin(), turn.getMaskMode(),
                turn.getStartMs(), turn.getEndMs(), turn.getConfidence());
    }

    private void validateReviewRequest(ReviewTranscriptRequest request) {
        if (request == null) {
            throw new TranscriptDomainException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Request body is required");
        }
        if (request.employeeSpeaker() == null || !request.employeeSpeaker().isAssignedRoleSpeaker()
                || request.userSpeaker() == null || !request.userSpeaker().isAssignedRoleSpeaker()) {
            throw new TranscriptDomainException(
                    HttpStatus.BAD_REQUEST, "INVALID_ROLE_MAPPING", "employeeSpeaker and userSpeaker must be A or B");
        }
        if (request.turns() == null || request.turns().isEmpty()) {
            throw new TranscriptDomainException(
                    HttpStatus.BAD_REQUEST, "EMPTY_TRANSCRIPT", "At least one utterance is required");
        }
        int total = request.contextRedacted() == null ? 0 : request.contextRedacted().length();
        if (request.turns().size() > 300 || total > 2000) {
            throw new TranscriptDomainException(HttpStatus.BAD_REQUEST, "REVIEW_TOO_LONG", "Review too long");
        }
        for (TurnInput turn : request.turns()) {
            if (turn == null || turn.speaker() == null || !turn.speaker().isAssignedRoleSpeaker()) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_SPEAKER", "Each reviewed utterance must specify speaker A or B");
            }
            if (turn.redactedText() == null || turn.redactedText().isBlank()
                    || turn.redactedText().length() > 2000 || (total += turn.redactedText().length()) > 30000
                    || turn.origin() == UtteranceOrigin.AUDIO_AI) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_UTTERANCE", "Utterance text must not be blank");
            }
        }
    }

    private AnalysisSession requireOwnedSession(long ownerId, long recordId) {
        return sessionRepository.findByIdAndOwnerId(recordId, ownerId)
                .filter(session -> session.getStatus() != State.DELETING)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "Record not found"));
    }

    private TranscriptRevision requireLatestRevision(long sessionId) {
        return revisionRepository.findTopBySessionIdOrderByVersionNoDesc(sessionId)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "TRANSCRIPT_NOT_FOUND", "Transcript not found"));
    }

    private void requireInitialReviewState(AnalysisSession session) {
        if (!session.canModifyInitialTranscript()) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "TRANSCRIPT_LOCKED", "Transcript can only be modified during initial review");
        }
    }

    private LocalDateTime utcNow() {
        return LocalDateTime.now(clock).atOffset(ZoneOffset.UTC).toLocalDateTime();
    }
}
