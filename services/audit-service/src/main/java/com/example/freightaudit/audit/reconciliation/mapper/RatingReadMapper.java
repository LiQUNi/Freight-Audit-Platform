package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算结果与明细读模型（P4-C，J0548–J0560）。分页/物化 CTE 与索引计划与原 JDBC 一致；
 * 空集合由调用者短路，避免生成 `in ()`。
 */
public interface RatingReadMapper {
    Map<String,Object> totals(@Param("space") String space,@Param("input") UUID input,@Param("run") UUID run);

    String storedStatistics(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> shipmentPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> ratingPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> ratingTariffs(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> expectedFor(@Param("space") String space,@Param("run") UUID run,
            @Param("revisions") List<UUID> revisions);

    List<Map<String,Object>> obligationCharges(@Param("space") String space,@Param("input") UUID input,
            @Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> obligationChargesPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> assessmentsByExpected(@Param("space") String space,@Param("run") UUID run,
            @Param("revisions") List<UUID> revisions);

    List<Map<String,Object>> assessmentsByCharges(@Param("space") String space,@Param("run") UUID run,
            @Param("charges") List<UUID> charges);

    List<Map<String,Object>> findingsFor(@Param("space") String space,@Param("assessments") List<UUID> assessments);

    List<Map<String,Object>> assessmentsForCharges(@Param("space") String space,@Param("run") UUID run,
            @Param("charges") List<UUID> charges);

    List<Map<String,Object>> unmatchedCharges(@Param("space") String space,@Param("input") UUID input);
}
