package com.example.freightaudit.audit.reconciliation.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 源事实（运单/对账单/收费行/修订/调整/重复复核/数据集/输入）查询与写入（P3-B，J0561–J0586、J0615–J0627）。
 * 锁（for update）、on conflict、修订不可变与状态 CAS 语义与原 JDBC 一致；事务边界仍由调用者控制。
 */
public interface SourceFactMapper {
    List<Map<String,Object>> adjustmentsDirect(@Param("space") String space,@Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> adjustmentsPending(@Param("space") String space,@Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> duplicateReviews(@Param("space") String space,@Param("lines") List<UUID> lines);

    Map<String,Object> adjustment(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> resolveOriginal(@Param("space") String space,@Param("carrier") String carrier,
            @Param("statement") String statement,@Param("line") String line);

    List<Map<String,Object>> revision(@Param("space") String space,@Param("revision") UUID revision);

    List<Map<String,Object>> revisionRow(@Param("space") String space,@Param("line") UUID line);

    Map<String,Object> lockAdjustment(@Param("space") String space,@Param("id") UUID id);

    void lockChargeLine(@Param("space") String space,@Param("line") UUID line);

    BigDecimal confirmedNet(@Param("space") String space,@Param("targetLine") UUID targetLine);

    int confirmAdjustment(@Param("targetRevision") UUID targetRevision,@Param("shipment") UUID shipment,
            @Param("reason") String reason,@Param("actor") String actor,@Param("space") String space,
            @Param("id") UUID id);

    int rejectAdjustment(@Param("reason") String reason,@Param("actor") String actor,
            @Param("space") String space,@Param("id") UUID id);

    Map<String,Object> revisionRaw(@Param("space") String space,@Param("id") UUID id);

    int insertChargeRevision(@Param("id") UUID id,@Param("space") String space,@Param("chargeLineId") Object chargeLineId,
            @Param("revision") int revision,@Param("shipment") UUID shipment,@Param("tracking") Object tracking,
            @Param("fee") Object fee,@Param("kind") Object kind,@Param("currency") Object currency,
            @Param("amount") BigDecimal amount,@Param("reportedGrams") Object reportedGrams,
            @Param("sourceDocument") Object sourceDocument,@Param("anchor") Object anchor,
            @Param("origin") Object origin,@Param("confirmed") Object confirmed);

    int movePendingAdjustments(@Param("newRevision") UUID newRevision,@Param("space") String space,
            @Param("oldRevision") UUID oldRevision);

    List<String> inputsForShipment(@Param("space") String space,@Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> duplicateCandidates(@Param("space") String space,@Param("shipment") UUID shipment,
            @Param("fee") String fee);

    List<Map<String,Object>> duplicateReview(@Param("space") String space,@Param("line") UUID line);

    int insertDuplicateReview(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("canonical") UUID canonical,@Param("state") String state,@Param("reason") String reason,
            @Param("actor") String actor);

    String existingDataset(@Param("space") String space,@Param("kind") String kind,@Param("sha") String sha);

    int insertDataset(@Param("id") UUID id,@Param("name") String name,@Param("kind") String kind,
            @Param("sha") String sha,@Param("body") String body,@Param("actor") String actor,
            @Param("space") String space);

    String datasetId(@Param("space") String space,@Param("kind") String kind,@Param("sha") String sha);

    String inputForDataset(@Param("space") String space,@Param("dataset") UUID dataset);

    int insertInput(@Param("id") UUID id,@Param("space") String space,@Param("dataset") UUID dataset,
            @Param("carrier") String carrier,@Param("contract") String contract,@Param("actor") String actor);

    String latestInput(@Param("space") String space,@Param("carrier") String carrier,@Param("contract") String contract);

    int copyShipmentRevisions(@Param("targetInput") UUID targetInput,@Param("space") String space,
            @Param("sourceInput") UUID sourceInput);

    String findShipment(@Param("space") String space,@Param("carrier") String carrier,@Param("normalized") String normalized);

    int insertShipment(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("normalized") String normalized);

    String shipmentId(@Param("space") String space,@Param("carrier") String carrier,@Param("normalized") String normalized);

    String findStatement(@Param("space") String space,@Param("carrier") String carrier,@Param("number") String number);

    int insertStatement(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("number") String number);

    String statementId(@Param("space") String space,@Param("carrier") String carrier,@Param("number") String number);

    String chargeLineId(@Param("space") String space,@Param("statement") UUID statement,
            @Param("externalLine") String externalLine);

    int insertChargeLine(@Param("id") UUID id,@Param("space") String space,@Param("statement") UUID statement,
            @Param("externalLine") String externalLine);

    List<Map<String,Object>> latestCharge(@Param("space") String space,@Param("line") UUID line);

    int insertChargeRevisionFile(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("revision") int revision,@Param("shipment") UUID shipment,@Param("tracking") String tracking,
            @Param("fee") String fee,@Param("kind") String kind,@Param("currency") String currency,
            @Param("amount") BigDecimal amount,@Param("sourceDocument") UUID sourceDocument,
            @Param("anchor") String anchor);

    int insertInputCharge(@Param("space") String space,@Param("input") UUID input,@Param("charge") UUID charge);

    int insertPendingAdjustment(@Param("id") UUID id,@Param("space") String space,@Param("source") UUID source,
            @Param("kind") String kind,@Param("shipment") UUID shipment,@Param("currency") String currency,
            @Param("reason") String reason,@Param("referenceStatement") String referenceStatement,
            @Param("referenceLine") String referenceLine,@Param("actor") String actor);

    /* ---------- 集合批量（P3-C，J0632–J0642） ---------- */

    /** 构造器映射行：大批量 IN/集合查询下避免 Map 自动映射的逐列反射开销（P3-C 性能门槛）。 */
    record ShipmentIdRow(UUID id,String trackingNormalized){}

    record StatementIdRow(UUID id,String statementNumber){}

    record ChargeLineIdRow(UUID id,UUID statementId,String externalLineId){}

    record LatestChargeRow(UUID id,UUID chargeLineId,Integer revision,String feeCode,String lineKind,
            BigDecimal originalAmount,UUID shipmentId,String currency){}

    List<ShipmentIdRow> shipmentIds(@Param("space") String space,@Param("carrier") String carrier,
            @Param("values") java.util.Collection<String> values);

    void insertShipments(@Param("rows") List<Map<String,Object>> rows);

    void batchShipmentRevisions(@Param("rows") List<Map<String,Object>> rows);

    List<StatementIdRow> statementIds(@Param("space") String space,@Param("carrier") String carrier,
            @Param("values") java.util.Collection<String> values);

    void insertStatements(@Param("rows") List<Map<String,Object>> rows);

    List<ChargeLineIdRow> chargeLineIds(@Param("space") String space,@Param("statements") List<UUID> statements,
            @Param("lines") List<String> lines);

    void insertChargeLines(@Param("rows") List<Map<String,Object>> rows);

    List<LatestChargeRow> latestCharges(@Param("space") String space,
            @Param("lines") java.util.Collection<UUID> lines);

    void batchChargeRevisions(@Param("rows") List<Map<String,Object>> rows);

    void batchInputCharges(@Param("rows") List<Map<String,Object>> rows);

    void batchPendingAdjustments(@Param("rows") List<Map<String,Object>> rows);
}
