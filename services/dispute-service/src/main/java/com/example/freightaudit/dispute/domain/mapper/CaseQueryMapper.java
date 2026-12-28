package com.example.freightaudit.dispute.domain.mapper;

import com.example.freightaudit.dispute.domain.CaseSearchQuery;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 案件只读模型：仅查询 dispute 本地表；金额/占用/状态写入、行锁与准入仍走原路径。
 * 显式 space 条件与 RLS 双约束保持不变。
 */
public interface CaseQueryMapper {
    List<Map<String,Object>> cases(@Param("space") String space);

    long countCases(@Param("space") String space,@Param("filter") CaseSearchQuery filter);

    List<Map<String,Object>> searchCases(@Param("space") String space,@Param("filter") CaseSearchQuery filter);

    Map<String,Object> detailRow(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> allocations(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> entries(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> differencesByLines(@Param("space") String space,@Param("lineIds") List<UUID> lineIds);

    List<Map<String,Object>> usedByDifferences(@Param("space") String space,@Param("differenceIds") List<UUID> differenceIds);

    List<Map<String,Object>> confirmedByLines(@Param("space") String space,@Param("lineIds") List<UUID> lineIds);

    List<Map<String,Object>> usedByLines(@Param("space") String space,@Param("lineIds") List<UUID> lineIds);

    Map<String,Object> caseRecord(@Param("space") String space,@Param("run") UUID run,@Param("tracking") String tracking);

    Boolean prior(@Param("space") String space,@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> runCases(@Param("space") String space,@Param("run") UUID run);
}
