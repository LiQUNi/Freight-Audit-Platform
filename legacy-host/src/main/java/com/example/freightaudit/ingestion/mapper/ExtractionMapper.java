package com.example.freightaudit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 提取记录与入库事件查询（J0211–J0216）。 */
public interface ExtractionMapper {
    int extractionInsert(@Param("id") UUID id,@Param("actor") String actor,@Param("filename") String filename,
            @Param("sha256") String sha256,@Param("rawBytes") byte[] rawBytes,@Param("rawText") String rawText,
            @Param("maskedText") String maskedText,@Param("space") String space);

    int extractionUpdateBody(@Param("body") String body,@Param("status") String status,@Param("id") UUID id);

    int extractionUpdateFailedBody(@Param("body") String body,@Param("error") String error,@Param("id") UUID id);

    int extractionUpdateFailed(@Param("error") String error,@Param("id") UUID id);

    List<Map<String,Object>> extractionLock(@Param("id") UUID id,@Param("space") String space);

    List<String> extractionPriorIngest(@Param("resourceId") String resourceId);
}
