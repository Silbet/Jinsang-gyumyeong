package com.jinsang.history;

import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

// JPA 쓰기와 소유자 검증 조회의 진입점. 저장소를 HTTP로 직접 노출하지 않는다.
public interface AnalysisSessionRepository extends Repository<AnalysisSession, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AnalysisSession s where s.id=:id and s.ownerId=:ownerId")
    Optional<AnalysisSession> lockOwned(@Param("id") long id, @Param("ownerId") long ownerId);

    AnalysisSession save(AnalysisSession session);

    Optional<AnalysisSession> findByIdAndOwnerId(long id, long ownerId);

    /**
     * 최초 STT 전사 작업을 원자적으로 선점한다.
     * STORED 또는 FAILED 상태이고 아직 대본 버전이 없는(currentVersion = 0) 본인 기록만 TRANSCRIBING으로 전환한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE AnalysisSession s
               SET s.status = com.jinsang.history.AnalysisSession$State.TRANSCRIBING,
                   s.errorCode = null
             WHERE s.id = :id
               AND s.ownerId = :ownerId
               AND s.currentVersion = 0
               AND (s.status = com.jinsang.history.AnalysisSession$State.STORED
                    OR s.status = com.jinsang.history.AnalysisSession$State.FAILED)
            """)
    int claimForTranscription(@Param("id") long id, @Param("ownerId") long ownerId);
}
