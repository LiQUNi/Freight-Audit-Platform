package com.example.freightaudit.audit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 队列页/统计/导出只读查询：筛选白名单与参数校验仍在 QueueRepository，
 * SQL 保持原 CTE、排序与 count/分页同谓词口径。
 */
public interface QueueQueryMapper {
    String runStatus(@Param("run") UUID run,@Param("space") String space);

    List<Map<String,Object>> rowsInSnapshot(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters,
            @Param("limit") Integer limit,@Param("offset") Integer offset);

    long count(@Param("run") UUID run,@Param("space") String space,@Param("today") String today,
            @Param("filters") Map<String,String> filters);

    Map<String,Object> summaryTotal(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    List<Map<String,Object>> summaryCurrencies(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    List<String> summaryStates(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    List<Map<String,Object>> summaryCarriers(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    List<Map<String,Object>> summaryDates(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    List<Map<String,Object>> summaryReasons(@Param("run") UUID run,@Param("space") String space,
            @Param("today") String today,@Param("filters") Map<String,String> filters);

    String statistics(@Param("run") UUID run,@Param("space") String space);
}
