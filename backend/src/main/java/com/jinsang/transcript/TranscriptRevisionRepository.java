package com.jinsang.transcript;

import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface TranscriptRevisionRepository extends Repository<TranscriptRevision, Long> {
    TranscriptRevision save(TranscriptRevision revision);

    Optional<TranscriptRevision> findTopBySessionIdOrderByVersionNoDesc(long sessionId);

    Optional<TranscriptRevision> findBySessionIdAndVersionNo(long sessionId, int versionNo);

    Optional<TranscriptRevision> findBySessionIdAndRequestKey(long sessionId, String requestKey);
}
