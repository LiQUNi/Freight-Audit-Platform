package com.example.freightaudit.audit.contract.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 合同—附件归属与人工费率映射（P3-A）；行锁、状态校验与审计事件语义保持原样。 */
public interface TariffAttachmentMapper {
    int countAttachments(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> consistentMappings(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> attachments(@Param("space") String space,@Param("version") UUID version);

    List<String> attachmentIdsByContent(@Param("space") String space,@Param("version") UUID version,
            @Param("sha256") String sha256);

    int attach(@Param("space") String space,@Param("version") UUID version,@Param("attachment") UUID attachment,
            @Param("sha256") String sha256);

    List<Map<String,Object>> versionByAttachment(@Param("space") String space,@Param("attachment") UUID attachment);

    List<Map<String,Object>> status(@Param("space") String space,@Param("version") UUID version);

    List<Map<String,Object>> mappings(@Param("space") String space,@Param("attachment") UUID attachment);

    int upsertMapping(@Param("space") String space,@Param("attachment") UUID attachment,@Param("field") String field,
            @Param("sheet") int sheet,@Param("row") int row,@Param("column") int column,
            @Param("raw") String raw,@Param("value") String value,@Param("actor") String actor);

    int clearMapping(@Param("space") String space,@Param("attachment") UUID attachment,@Param("field") String field);

    List<Map<String,Object>> lockEditable(@Param("space") String space,@Param("version") UUID version);

    int event(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
