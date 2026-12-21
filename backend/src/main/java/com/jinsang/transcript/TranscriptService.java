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
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TranscriptService {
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
     * 판단 유보(NEEDS_INFO) 상태의 기록에 대해 기존 대본 버전을 보존하고 새 보완 버전(최대 2회, v2~v3)을 생성한다.
     * 동일 보완 요청의 응답 유실 재전송은 기존 보완 버전을 재사용한다.
     */
    @Transactional
    public SupplementOutcome createSupplement(long ownerId, long recordId, ReviewTranscriptRequest request) {
        validateReviewRequest(request);

        AnalysisSession session = sessionRepository.lockOwned(recordId, ownerId)
                .filter(s -> s.getStatus() != State.DELETING)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "No record"));
        if (session.getStatus() == State.PENDING_REVIEW && session.getCurrentVersion() >= 2) {
            TranscriptRevision existing = requireLatestRevision(session.getId());
            if (existing.getMaskState() == MaskState.REVIEWED) {
                List<Utterance> candidate = buildConfirmedUtterances(existing.getId(), request.turns());
                List<Utterance> saved = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(existing.getId());
                if (matchesReviewedRevision(existing, saved, request, candidate)) {
                    return new SupplementOutcome(false,
                            TranscriptResponse.from(session.getId(), session.getStatus().name(), existing, saved));
                }
            }
            throw lockedReview();
        }
        if (session.getStatus() == State.LIMIT_REACHED) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_LIMIT_REACHED", "Supplement limit reached");
        }
        if (session.getStatus() != State.NEEDS_INFO) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_NOT_ALLOWED", "Supplement is only allowed when NEEDS_INFO");
        }
        int nextVersion = session.getCurrentVersion() + 1;
        if (nextVersion < 2 || nextVersion > 3) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "SUPPLEMENT_LIMIT_REACHED", "Supplement limit reached");
        }
        TranscriptRevision latest = requireLatestRevision(session.getId());
        if (latest.getMaskState() != MaskState.REVIEWED) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "REVIEW_REQUIRED", "Initial review must be confirmed before supplement");
        }
        // 새 버전을 INSERT하기 전에 발언 제약(수동 가림·두 화자·시각 규칙)을 먼저 검증한다.
        buildConfirmedUtterances(latest.getId(), request.turns());

        LocalDateTime now = utcNow();
        TranscriptRevision revision = TranscriptRevision.initialPending(session.getId(), nextVersion, now);
        revision.confirmReview(request.employeeSpeaker(), request.userSpeaker(), request.contextRedacted(), now);
        revision = revisionRepository.save(revision);
        List<Utterance> updated = buildConfirmedUtterances(revision.getId(), request.turns());
        List<Utterance> savedUtterances = utteranceRepository.saveAll(updated);
        session.markPendingReview(nextVersion);
        sessionRepository.save(session);

        return new SupplementOutcome(true,
                TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, savedUtterances));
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
