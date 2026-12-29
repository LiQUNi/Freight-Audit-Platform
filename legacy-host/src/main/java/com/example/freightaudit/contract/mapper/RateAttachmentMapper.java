package com.example.freightaudit.contract.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 费率附件、行、映射与发布门槛（J0090–J0119）。 */
public interface RateAttachmentMapper {
    List<String> rateVersionStatus(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateCompleted(@Param("space") String space,@Param("version") UUID version,
            @Param("sha256") String sha256);

    List<UUID> rateSourceId(@Param("space") String space,@Param("sha256") String sha256);

    int rateInsertSource(@Param("id") UUID id,@Param("space") String space,@Param("sha256") String sha256,
            @Param("mediaType") String mediaType,@Param("filename") String filename,@Param("size") long size,
            @Param("actor") String actor,@Param("content") byte[] content);

    int rateInsertAttachment(@Param("id") UUID id,@Param("space") String space,@Param("source") UUID source,
            @Param("sha256") String sha256,@Param("filename") String filename,@Param("size") long size,
            @Param("actor") String actor);

    int rateAttach(@Param("space") String space,@Param("version") UUID version,@Param("attachment") UUID attachment,
            @Param("sha256") String sha256);

    int rateInsertRows(@Param("rows") List<Map<String,Object>> rows);

    int rateFinish(@Param("sheets") String sheets,@Param("rows") int rows,@Param("space") String space,
            @Param("attachment") UUID attachment);

    int rateFail(@Param("reason") String reason,@Param("space") String space,@Param("attachment") UUID attachment);

    List<Map<String,Object>> rateSummary(@Param("space") String space,@Param("attachment") UUID attachment);

    List<Map<String,Object>> rateList(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateMappings(@Param("space") String space,@Param("attachment") UUID attachment);

    List<Map<String,Object>> rateAttachments(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateVersionOf(@Param("space") String space,@Param("attachment") UUID attachment);

    List<UUID> rateAttachmentIdForContent(@Param("space") String space,@Param("version") UUID version,
            @Param("sha256") String sha256);

    int rateUpsertMapping(@Param("space") String space,@Param("attachment") UUID attachment,@Param("field") String field,
            @Param("sheet") int sheet,@Param("rowNo") int rowNo,@Param("column") int column,
            @Param("raw") String raw,@Param("value") String value,@Param("actor") String actor);

    List<Map<String,Object>> rateAttachmentStatus(@Param("space") String space,@Param("attachment") UUID attachment);

    int rateDeleteMapping(@Param("space") String space,@Param("attachment") UUID attachment,@Param("field") String field);

    List<UUID> rateSourceDocument(@Param("space") String space,@Param("attachment") UUID attachment);

    int rateConsistentAttachmentCount(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateConsistentMappings(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateAttachmentIds(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateVersionMappings(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> rateRowsHeader(@Param("space") String space,@Param("attachment") UUID attachment);

    int rateRowCount(@Param("space") String space,@Param("attachment") UUID attachment,@Param("sheet") int sheet);

    List<Map<String,Object>> rateRows(@Param("space") String space,@Param("attachment") UUID attachment,
            @Param("sheet") int sheet,@Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> rateMappingVersion(@Param("space") String space,@Param("attachment") UUID attachment);

    List<Map<String,Object>> rateCells(@Param("space") String space,@Param("attachment") UUID attachment,
            @Param("sheet") int sheet,@Param("rowNo") int rowNo);

    int rateEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
