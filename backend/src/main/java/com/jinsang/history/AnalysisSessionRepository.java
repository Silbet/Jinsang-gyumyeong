package com.jinsang.history;

import org.springframework.data.repository.Repository;

// JPA 쓰기의 출발점. 저장소를 HTTP로 노출하지 않는다.
interface AnalysisSessionRepository extends Repository<AnalysisSession, Long> {
    AnalysisSession save(AnalysisSession session);
}
