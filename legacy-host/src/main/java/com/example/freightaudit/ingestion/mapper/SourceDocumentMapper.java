package com.example.freightaudit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 单据读取与原件字节（J0230–J0234）。 */
public interface SourceDocumentMapper {
    List<Map<String,Object>> documentList(@Param("space") String space,@Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> documentGet(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> documentForExtraction(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> documentForCandidate(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> documentContent(@Param("space") String space,@Param("id") UUID id);
}
