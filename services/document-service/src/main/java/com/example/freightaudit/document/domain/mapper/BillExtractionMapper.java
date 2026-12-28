package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 旧账单提取不可变记录与事件；模型/脱敏调用仍在事务外由 BillExtractionService 编排。 */
public interface BillExtractionMapper {
    int insertExtraction(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("filename") String filename,@Param("sha256") String sha256,@Param("rawBytes") byte[] rawBytes,
            @Param("rawText") String rawText,@Param("maskedText") String maskedText);

    int updateExtractionBody(@Param("id") UUID id,@Param("space") String space,@Param("body") String body,
            @Param("status") String status);

    int updateExtractionBodyFailed(@Param("id") UUID id,@Param("space") String space,@Param("body") String body,
            @Param("reason") String reason);

    int updateExtractionFailed(@Param("id") UUID id,@Param("space") String space,@Param("reason") String reason);

    Map<String,Object> saved(@Param("space") String space,@Param("id") UUID id);

    Map<String,Object> rawBytes(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> list(@Param("space") String space,@Param("limit") int limit);

    int insertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);
}
