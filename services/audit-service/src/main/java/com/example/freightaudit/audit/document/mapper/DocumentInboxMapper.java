package com.example.freightaudit.audit.document.mapper;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** document ExtractionReady 收件箱与候选投影（P3-A，J0470–J0476）。 */
public interface DocumentInboxMapper {
    int insertEvent(@Param("eventId") UUID eventId,@Param("consumer") String consumer,@Param("space") String space,
            @Param("eventType") String eventType,@Param("aggregateId") UUID aggregateId,
            @Param("digest") String digest,@Param("payload") String payload);

    List<String> digests(@Param("eventId") UUID eventId,@Param("space") String space);

    int insertCandidateRef(@Param("space") String space,@Param("id") UUID id,@Param("purpose") String purpose,
            @Param("sourceKind") String sourceKind,@Param("parseStatus") String parseStatus,
            @Param("sourceHash") String sourceHash,@Param("extractionVersion") String extractionVersion);

    List<Integer> billExists(@Param("space") String space,@Param("candidateId") UUID candidateId);

    int insertBillReview(@Param("id") UUID id,@Param("space") String space,@Param("taskId") UUID taskId,
            @Param("candidateId") UUID candidateId,@Param("sourceDocumentId") UUID sourceDocumentId,
            @Param("sourceKind") String sourceKind,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("statement") String statement,@Param("actor") String actor);

    List<Integer> deliveredExists(@Param("space") String space,@Param("candidateId") String candidateId);

    List<String> sourceCandidate(@Param("space") String space,@Param("sourceDocumentId") String sourceDocumentId);
}
