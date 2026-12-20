package com.jinsang.history;

import java.util.Optional;
import org.springframework.data.repository.Repository;

// JPA 쓰기와 소유자 검증 조회의 진입점. 저장소를 HTTP로 직접 노출하지 않는다.
public interface AnalysisSessionRepository extends Repository<AnalysisSession, Long> {
    AnalysisSession save(AnalysisSession session);

    Optional<AnalysisSession> findByIdAndOwnerId(long id, long ownerId);
}
