package com.jinsang.history;

import com.jinsang.history.HistorySearchService.Status;
import com.jinsang.history.HistorySearchService.Verdict;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface HistoryReadMapper {
    record HistoryRow(long id, LocalDateTime savedAtUtc, Status status, Verdict finalVerdict,
                      boolean hasAudio, String resultSummary, String responseJson,
                      String assessmentsJson, String reviewedContext) {}

    @org.apache.ibatis.annotations.Select("""
            SELECT saved_at FROM analysis_session WHERE id=#{id} AND owner_id=#{ownerId}
              AND status NOT IN ('RECEIVING', 'DELETING')
            """)
    LocalDateTime findBoundary(@Param("ownerId") long ownerId, @Param("id") long id);

    List<HistoryRow> search(
            @Param("ownerId") long ownerId,
            @Param("from") LocalDateTime from,
            @Param("until") LocalDateTime until,
            @Param("status") Status status,
            @Param("verdict") Verdict verdict,
            @Param("afterTime") LocalDateTime afterTime,
            @Param("afterId") Long afterId,
            @Param("limit") int limit);
}
