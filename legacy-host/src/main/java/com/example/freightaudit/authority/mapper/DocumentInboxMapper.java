package com.example.freightaudit.authority.mapper;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 宿主 document 交接事件收件箱与候选投影（J0001–J0005）。 */
public interface DocumentInboxMapper {
    int inboxInsertEvent(@Param("eventId") UUID eventId,@Param("space") String space,@Param("eventType") String eventType,
            @Param("aggregateId") UUID aggregateId,@Param("digest") String digest,@Param("payload") String payload);

    List<String> inboxDigests(@Param("eventId") UUID eventId);

    int inboxInsertCandidateRef(@Param("space") String space,@Param("id") UUID id,@Param("actor") String actor,
            @Param("sourceHash") String sourceHash,@Param("parseStatus") String parseStatus,
            @Param("sourceKind") String sourceKind,@Param("purpose") String purpose);

    List<Integer> inboxDeliveredExists(@Param("space") String space,@Param("candidateId") String candidateId);

    List<String> inboxSourceCandidate(@Param("space") String space,@Param("sourceDocumentId") String sourceDocumentId);
}
