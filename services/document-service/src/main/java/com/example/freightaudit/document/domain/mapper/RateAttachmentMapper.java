package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;

/** 费率附件原件、解析行批量写入与摘要/行分页读模型。 */
public interface RateAttachmentMapper {
    List<UUID> sourceIds(@Param("space") String space,@Param("sha256") String sha256);

    int insertSourceDocumentBytes(@Param("id") UUID id,@Param("space") String space,@Param("sha256") String sha256,
            @Param("mediaType") String mediaType,@Param("filename") String filename,@Param("byteSize") long byteSize,
            @Param("actor") String actor,@Param("bytes") byte[] bytes);

    int insertAttachment(@Param("id") UUID id,@Param("space") String space,@Param("sourceId") UUID sourceId,
            @Param("sha256") String sha256,@Param("filename") String filename,@Param("byteSize") long byteSize,
            @Param("actor") String actor);

    int insertRows(@Param("rows") String rows);

    int finishAttachment(@Param("space") String space,@Param("id") UUID id,@Param("sheets") String sheets,
            @Param("rows") int rows);

    int failAttachment(@Param("space") String space,@Param("id") UUID id,@Param("diagnostic") String diagnostic);

    Map<String,Object> summaryRow(@Param("space") String space,@Param("id") UUID id);

    Map<String,Object> header(@Param("space") String space,@Param("id") UUID id);

    int countRows(@Param("space") String space,@Param("attachment") UUID attachment,@Param("sheet") int sheet);

    List<Map<String,Object>> rowsPage(@Param("space") String space,@Param("attachment") UUID attachment,
            @Param("sheet") int sheet,@Param("limit") int limit,@Param("offset") int offset);

    Map<String,Object> source(@Param("space") String space,@Param("attachment") UUID attachment);

    void streamSourceContent(@Param("space") String space,@Param("attachment") UUID attachment,
            ResultHandler<BinaryStream> handler);

    int insertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);
}
