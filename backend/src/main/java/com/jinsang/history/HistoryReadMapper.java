package com.jinsang.history;

import com.jinsang.history.HistorySearchService.Item;
import com.jinsang.history.HistorySearchService.Status;
import com.jinsang.history.HistorySearchService.Verdict;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface HistoryReadMapper {
    List<Item> search(
            @Param("ownerId") long ownerId,
            @Param("from") LocalDateTime from,
            @Param("until") LocalDateTime until,
            @Param("status") Status status,
            @Param("verdict") Verdict verdict,
            @Param("afterTime") LocalDateTime afterTime,
            @Param("afterId") Long afterId,
            @Param("limit") int limit);
}
