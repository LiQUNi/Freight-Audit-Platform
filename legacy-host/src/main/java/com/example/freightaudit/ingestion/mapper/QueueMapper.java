package com.example.freightaudit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 队列快照读模型与案件叠加（J0217–J0229）。 */
public interface QueueMapper {
    List<String> queueRunStatus(@Param("run") UUID run,@Param("space") String space);

    List<Map<String,Object>> queueRows(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params,
            @Param("limit") Integer limit,@Param("offset") Integer offset);

    long queueCount(@Param("space") String space,@Param("run") UUID run,@Param("today") String today,
            @Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<Map<String,Object>> queueSummaryTotal(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<Map<String,Object>> queueSummaryCurrencies(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<String> queueSummaryStates(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<Map<String,Object>> queueChartCarriers(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<Map<String,Object>> queueChartDates(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params);

    List<Map<String,Object>> queueChartReasons(@Param("space") String space,@Param("run") UUID run,
            @Param("today") String today,@Param("filters") String filters,@Param("params") Map<String,Object> params,
            @Param("reasonCodeLabel") String reasonCodeLabel);

    List<Map<String,Object>> queueStatistics(@Param("run") UUID run,@Param("space") String space);

    List<Map<String,Object>> queueComposerCases(@Param("space") String space,@Param("run") UUID run);
}
