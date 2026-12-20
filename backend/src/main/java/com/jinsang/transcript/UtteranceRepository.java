package com.jinsang.transcript;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UtteranceRepository extends JpaRepository<Utterance, Long> {
    List<Utterance> findByRevisionIdOrderBySeqNoAsc(long revisionId);

    void deleteByRevisionId(long revisionId);
}
