package com.jinsang.history;

import java.util.Optional;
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
}
