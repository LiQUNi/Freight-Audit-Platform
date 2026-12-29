package com.example.freightaudit.contract.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：候选页/块证据读取（J0018–J0021）。 */
public interface CandidateEvidenceMapper {
    List<UUID> evidenceCandidateExists(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Map<String,Object>> evidencePages(@Param("space") String space,@Param("candidate") UUID candidate);

    List<UUID> evidenceDocxCandidateExists(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Map<String,Object>> evidenceBlocks(@Param("space") String space,@Param("candidate") UUID candidate);
}
