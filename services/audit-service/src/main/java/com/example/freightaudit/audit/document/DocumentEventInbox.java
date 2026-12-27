package com.example.freightaudit.audit.document;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * document ExtractionReady → audit inbox（C3）。
 * 先验签再幂等消费；消费成功后只写 tariff_candidate_ref 引用快照。
 * 同 eventId 不同载荷 409；候选正文/页图/原件仍由 document 提供，audit 不保存原件字节。
 */
@Service
public class DocumentEventInbox {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    private final byte[] secret;
    public DocumentEventInbox(JdbcTemplate jdbc,TenantTransactions transactions,
            @Value("${audit.document.event-secret:}") String secret){
        this.jdbc=jdbc;this.transactions=transactions;
        this.secret=(secret==null?"":secret).getBytes(StandardCharsets.UTF_8);
    }
    public boolean configured(){return secret.length>=16;}

    public Map<String,Object> receive(byte[] body,String signature){
        if(!configured())throw new AuditApiException(503,"AUDIT_UNAVAILABLE","事件共享密钥未配置，已拒绝交付");
        if(body==null||body.length==0)throw AuditApiException.validation("事件载荷为空");
        requireSignature(body,signature);
        JsonNode event;
        try{event=Json.parse(new String(body,StandardCharsets.UTF_8));}
        catch(IllegalArgumentException failure){throw AuditApiException.validation("事件不是有效 JSON");}
        String eventType=Json.s(event,"eventType"),schema=Json.s(event,"schemaVersion"),producer=Json.s(event,"producer");
        String eventId=Json.s(event,"eventId"),space=Json.s(event,"space"),aggregate=Json.s(event,"aggregateId");
        JsonNode payload=event.path("payload");
        if(!"ExtractionReady".equals(eventType)||!"1.0".equals(schema)||!"document".equals(producer))
            throw AuditApiException.validation("事件类型/版本/生产者不受支持");
        if(!eventId.matches("^[0-9a-fA-F-]{36}$")||!aggregate.matches("^[0-9a-fA-F-]{36}$"))
            throw AuditApiException.validation("事件标识无效");
        if(space.isBlank()||!payload.isObject()||Json.s(payload,"candidateId").isBlank()
                ||Json.s(payload,"extractionId").isBlank()||Json.s(payload,"sourceDocumentId").isBlank())
            throw AuditApiException.validation("事件缺少候选/提取/原件标识");
        String digest=sha256(body);
        return transactions.recovery(space,()->{
            int inserted;
            try{
                inserted=jdbc.update("""
                    insert into audit_document_event_inbox(event_id,consumer,space,event_type,aggregate_id,payload_digest,payload)
                    values(?,?,?,?,?,?,?::jsonb) on conflict(event_id) do nothing
                    """,UUID.fromString(eventId),"audit-candidate",space,eventType,UUID.fromString(aggregate),
                    digest,new String(body,StandardCharsets.UTF_8));
            }catch(DataAccessException failure){
                throw AuditApiException.validation("事件字段与 inbox 约束不符");
            }
            if(inserted==0){
                var digests=jdbc.queryForList("select payload_digest from audit_document_event_inbox where event_id=? and space=?",
                    String.class,UUID.fromString(eventId),space);
                if(digests.isEmpty())throw new AuditApiException(409,"DUPLICATE_EVENT","同事件标识已存在但不可见");
                if(!digests.getFirst().equals(digest))
                    throw new AuditApiException(409,"DUPLICATE_REQUEST","同事件标识载荷不同，拒绝覆盖");
                return result("DUPLICATE",eventId);
            }
            project(space,payload);
            return result("CONSUMED",eventId);
        });
    }

    /**
     * 本地只读投影：与宿主过渡 inbox 同字段口径（V3-02），audit 只用它校验候选可用性。
     * 冲突时保持首次写入，不覆盖既有限定；事件级摘要不同已在上层拒绝。
     */
    private void project(String space,JsonNode payload){
        String candidate=Json.s(payload,"candidateId");
        String sourceHash=Json.s(payload,"sourceSha256");
        if(!candidate.matches("^[0-9a-fA-F-]{36}$")||sourceHash.isBlank())throw AuditApiException.validation("候选或来源摘要无效");
        String parseStatus=Json.s(payload,"parseStatus");
        if(parseStatus.isBlank())parseStatus="READY";
        if(!Set.of("READY","LEGACY","FAILED").contains(parseStatus))parseStatus="READY";
        String sourceKind=Json.s(payload.path("candidate"),"sourceKind");
        if(sourceKind.isBlank())sourceKind=Json.s(payload,"sourceKind");
        if(!Set.of("PDF","DOCX","IMAGE","SHEET").contains(sourceKind))sourceKind="PDF";
        String purpose="BILL".equals(Json.s(payload,"purpose"))?"BILL":"CONTRACT";
        String extraction=Json.s(payload,"extractionId");
        jdbc.update("""
            insert into tariff_candidate_ref(space,id,purpose,source_kind,parse_status,source_hash,extraction_version)
            values(?,?,?,?,?,?,?)
            on conflict(space,id) do nothing
            """,space,UUID.fromString(candidate),purpose,sourceKind,parseStatus,sourceHash,
            extraction.length()>80?extraction.substring(0,80):extraction);
        if("BILL".equals(purpose))projectBill(space,payload,candidate);
    }

    /**
     * D：账单原件解析完成后只创建 audit 的“账单—行”复核快照（READY，0 行待人工录入）。
     * 页图/候选正文仍在 document；这里只保留 candidate/task/原件受控引用与账单号。
     */
    private void projectBill(String space,JsonNode payload,String candidate){
        var context=payload.path("context");
        String carrier=Json.s(context,"carrier"),contract=Json.s(context,"contract"),statement=Json.s(context,"statement");
        if(carrier.isBlank()||contract.isBlank()||statement.isBlank()
                ||carrier.length()>80||contract.length()>80||statement.length()>80)
            throw AuditApiException.validation("账单事件缺少承运商/合同/账单号");
        String task=Json.s(payload,"taskId"),source=Json.s(payload,"sourceDocumentId");
        if(!task.matches("^[0-9a-fA-F-]{36}$")||!source.matches("^[0-9a-fA-F-]{36}$"))
            throw AuditApiException.validation("账单事件缺少任务或原件标识");
        String actor=Json.s(payload,"actor");
        if(actor.isBlank()||actor.length()>80)actor="document";
        String sourceKind=Json.s(payload,"sourceKind");
        if(!Set.of("PDF","IMAGE").contains(sourceKind))sourceKind="PDF";
        var existing=jdbc.queryForList("select 1 from bill_review where space=? and candidate_id=? limit 1",
            Integer.class,space,UUID.fromString(candidate));
        if(!existing.isEmpty())return;
        try{
            jdbc.update("""
                insert into bill_review(id,space,task_id,candidate_id,source_document_id,source_kind,carrier,
                 contract_number,statement_number,status,filled_by)
                values(?,?,?,?,?,?,?,?,?,'READY',?)
                """,UUID.randomUUID(),space,UUID.fromString(task),UUID.fromString(candidate),UUID.fromString(source),
                sourceKind,carrier,contract,statement,actor);
        }catch(DataAccessException failure){
            throw AuditApiException.validation("账单候选与复核快照字段不符");
        }
    }

    /** 页面可见性只来自已消费事件：没有交接记录不得把候选当作可确认。 */
    public boolean delivered(String space,String candidateId){
        return !jdbc.queryForList("select 1 from audit_document_event_inbox where space=? and payload->'payload'->>'candidateId'=? limit 1",
            Integer.class,space,candidateId).isEmpty();
    }
    public String sourceCandidate(String space,String sourceDocumentId){
        var rows=jdbc.queryForList("""
            select payload->'payload'->>'candidateId' from audit_document_event_inbox
             where space=? and payload->'payload'->>'sourceDocumentId'=? order by received_at desc limit 1
            """,String.class,space,sourceDocumentId);
        return rows.isEmpty()?null:rows.getFirst();
    }

    private void requireSignature(byte[] body,String signature){
        String expected=hmac(body);
        String actual=toHex(signature);
        if(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),actual.getBytes(StandardCharsets.UTF_8)))
            throw AuditApiException.unauthenticated("事件签名无效");
    }
    private String hmac(byte[] body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        }catch(Exception failure){throw new IllegalStateException("无法计算事件签名",failure);}
    }
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw AuditApiException.unauthenticated("事件签名缺失");
        return value;
    }
    private static String sha256(byte[] body){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch(Exception failure){throw new IllegalStateException("无法计算事件摘要",failure);}
    }
    private static Map<String,Object> result(String status,String eventId){
        var out=new LinkedHashMap<String,Object>();
        out.put("status",status);out.put("eventId",eventId);
        return out;
    }
}
