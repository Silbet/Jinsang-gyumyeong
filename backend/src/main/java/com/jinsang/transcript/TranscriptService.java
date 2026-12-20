package com.jinsang.transcript;

import com.jinsang.history.AnalysisSession;
import com.jinsang.history.AnalysisSessionRepository;
import com.jinsang.transcript.ReviewTranscriptRequest.TurnInput;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttException;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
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
    private final SttClient sttClient;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    @Autowired
    public TranscriptService(AnalysisSessionRepository sessionRepository,
                             TranscriptRevisionRepository revisionRepository,
                             UtteranceRepository utteranceRepository,
                             SttClient sttClient,
                             PlatformTransactionManager transactionManager) {
        this(sessionRepository, revisionRepository, utteranceRepository,
                sttClient, transactionManager, Clock.systemUTC());
    }

    TranscriptService(AnalysisSessionRepository sessionRepository,
                      TranscriptRevisionRepository revisionRepository,
                      UtteranceRepository utteranceRepository,
                      SttClient sttClient,
                      PlatformTransactionManager transactionManager,
                      Clock clock) {
        this.sessionRepository = Objects.requireNonNull(sessionRepository);
        this.revisionRepository = Objects.requireNonNull(revisionRepository);
        this.utteranceRepository = Objects.requireNonNull(utteranceRepository);
        this.sttClient = Objects.requireNonNull(sttClient);
        this.transactionTemplate = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.clock = Objects.requireNonNull(clock);
    }

    /**
     * 외부 STT 호출을 DB 트랜잭션 밖에서 수행하고, 대본 DB 커밋 완료 직후 외부 전사 데이터 삭제를 호출한다.
     */
    public TranscriptResponse transcribeAndStore(long ownerId, long recordId, byte[] audioBytes, String contentType) {
        if (audioBytes == null || audioBytes.length == 0) {
            throw new TranscriptDomainException(HttpStatus.BAD_REQUEST, "EMPTY_AUDIO", "Audio file must not be empty");
        }

        transactionTemplate.executeWithoutResult(status -> {
            AnalysisSession session = requireOwnedSession(ownerId, recordId);
            if (!session.canRunInitialStt()) {
                throw new TranscriptDomainException(
                        HttpStatus.CONFLICT, "INVALID_RECORD_STATE", "Record cannot run STT in current state");
            }
        });

        SttTranscription transcription;
        try {
            transcription = sttClient.transcribe(audioBytes, contentType);
        } catch (SttException ex) {
            recordSttErrorBestEffort(ownerId, recordId, ex.errorCode().name());
            throw ex;
        }

        TranscriptResponse saved = transactionTemplate.execute(status -> persistSttResult(ownerId, recordId, transcription));
        sttClient.deleteExternalTranscript(transcription.externalTranscriptId());
        return saved;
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

        AnalysisSession session = requireOwnedSession(ownerId, recordId);
        requireModifiableState(session);
        TranscriptRevision revision = requireLatestRevision(session.getId());
        revision.assignRoles(request.employeeSpeaker(), request.userSpeaker());
        revisionRepository.save(revision);
        List<Utterance> utterances = utteranceRepository.findByRevisionIdOrderBySeqNoAsc(revision.getId());
        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, utterances);
    }

    @Transactional
    public TranscriptResponse confirmReview(long ownerId, long recordId, ReviewTranscriptRequest request) {
        validateReviewRequest(request);

        AnalysisSession session = requireOwnedSession(ownerId, recordId);
        requireModifiableState(session);
        TranscriptRevision revision = requireLatestRevision(session.getId());

        utteranceRepository.deleteByRevisionId(revision.getId());
        utteranceRepository.flush();

        List<Utterance> updated = new ArrayList<>(request.turns().size());
        int seqNo = 1;
        for (TurnInput turn : request.turns()) {
            UtteranceOrigin origin = turn.origin() == null ? UtteranceOrigin.CORRECTED : turn.origin();
            MaskMode maskMode = turn.maskMode() == null ? MaskMode.NONE : turn.maskMode();
            if (maskMode == MaskMode.AUTO || maskMode == MaskMode.ADJUSTED) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_MASK_MODE", "Only manual masking (NONE or MANUAL) is allowed");
            }
            try {
                updated.add(Utterance.of(
                        revision.getId(),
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

        List<Utterance> savedUtterances = utteranceRepository.saveAll(updated);
        revision.confirmReview(
                request.employeeSpeaker(),
                request.userSpeaker(),
                request.contextRedacted(),
                utcNow());
        revisionRepository.save(revision);
        session.markTranscriptReady(revision.getVersionNo());
        sessionRepository.save(session);

        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, savedUtterances);
    }

    private TranscriptResponse persistSttResult(long ownerId, long recordId, SttTranscription transcription) {
        AnalysisSession session = requireOwnedSession(ownerId, recordId);
        if (!session.canRunInitialStt()) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "INVALID_RECORD_STATE", "Record state changed during STT");
        }
        int nextVersion = Math.max(session.getCurrentVersion(),
                revisionRepository.findTopBySessionIdOrderByVersionNoDesc(session.getId())
                        .map(TranscriptRevision::getVersionNo)
                        .orElse(0)) + 1;

        TranscriptRevision revision = revisionRepository.save(
                TranscriptRevision.initialPending(session.getId(), nextVersion, utcNow()));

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
        session.markTranscriptReady(nextVersion);
        sessionRepository.save(session);

        return TranscriptResponse.from(session.getId(), session.getStatus().name(), revision, savedUtterances);
    }

    private void recordSttErrorBestEffort(long ownerId, long recordId, String errorCode) {
        transactionTemplate.executeWithoutResult(status ->
                sessionRepository.findByIdAndOwnerId(recordId, ownerId).ifPresent(session -> {
                    session.recordError(errorCode);
                    sessionRepository.save(session);
                }));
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
        for (TurnInput turn : request.turns()) {
            if (turn == null || turn.speaker() == null || !turn.speaker().isAssignedRoleSpeaker()) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_SPEAKER", "Each reviewed utterance must specify speaker A or B");
            }
            if (turn.redactedText() == null || turn.redactedText().isBlank()) {
                throw new TranscriptDomainException(
                        HttpStatus.BAD_REQUEST, "INVALID_UTTERANCE", "Utterance text must not be blank");
            }
        }
    }

    private AnalysisSession requireOwnedSession(long ownerId, long recordId) {
        return sessionRepository.findByIdAndOwnerId(recordId, ownerId)
                .filter(session -> session.getStatus() != AnalysisSession.State.DELETING)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "Record not found"));
    }

    private TranscriptRevision requireLatestRevision(long sessionId) {
        return revisionRepository.findTopBySessionIdOrderByVersionNoDesc(sessionId)
                .orElseThrow(() -> new TranscriptDomainException(
                        HttpStatus.NOT_FOUND, "TRANSCRIPT_NOT_FOUND", "Transcript not found"));
    }

    private void requireModifiableState(AnalysisSession session) {
        if (!session.canModifyTranscript()) {
            throw new TranscriptDomainException(
                    HttpStatus.CONFLICT, "TRANSCRIPT_LOCKED", "Transcript cannot be modified in current state");
        }
    }

    private LocalDateTime utcNow() {
        return LocalDateTime.now(clock).atOffset(ZoneOffset.UTC).toLocalDateTime();
    }
}
