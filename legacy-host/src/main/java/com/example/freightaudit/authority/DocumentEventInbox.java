package com.example.freightaudit.authority;

import com.example.freightaudit.Json;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * document ExtractionReady → 宿主审核候选 inbox（过渡宿主）。
 * 只接收已签名事件；eventId 幂等，同事件不同载荷按 409 拒绝；不保存原件字节或模型原文。
 */
@Service
public class DocumentEventInbox {
    private final JdbcTemplate jdbc;
    private final byte[] secret;
    public DocumentEventInbox(JdbcTemplate jdbc,@Value("${audit.internal.secret:}") String secret){
        this.jdbc=jdbc;this.secret=secret.getBytes(StandardCharsets.UTF_8);
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> receive(byte[] body,String signature){
        if(secret.length<16)throw new InternalCallException(503,"IDENTITY_UNAVAILABLE","事件共享密钥未配置，已拒绝交付");
        if(body==null||body.length==0)throw new InternalCallException(400,"VALIDATION","事件载荷为空");
        if(!MessageDigest.isEqual(hmac(body).getBytes(StandardCharsets.UTF_8),toHex(signature).getBytes(StandardCharsets.UTF_8)))
            throw new InternalCallException(401,"UNAUTHENTICATED","事件签名无效");
        JsonNode event;
        try{event=Json.parse(new String(body,StandardCharsets.UTF_8));}
        catch(IllegalArgumentException failure){throw new InternalCallException(400,"VALIDATION","事件不是有效 JSON");}
        String eventType=event.path("eventType").asText(""),schema=event.path("schemaVersion").asText("");
        String producer=event.path("producer").asText("");
        String eventId=event.path("eventId").asText(""),space=event.path("space").asText("");
        String aggregate=event.path("aggregateId").asText("");
        JsonNode payload=event.path("payload");
        if(!"ExtractionReady".equals(eventType)||!"1.0".equals(schema)||!"document".equals(producer))
            throw new InternalCallException(400,"VALIDATION","事件类型/版本/生产者不受支持");
        if(!eventId.matches("^[0-9a-fA-F-]{36}$")||!aggregate.matches("^[0-9a-fA-F-]{36}$"))
            throw new InternalCallException(400,"VALIDATION","事件标识无效");
        if(space.isBlank()||!payload.isObject()||payload.path("candidateId").asText("").isBlank()
                ||payload.path("extractionId").asText("").isBlank()||payload.path("sourceDocumentId").asText("").isBlank())
            throw new InternalCallException(400,"VALIDATION","事件缺少候选/提取/原件标识");
        String digest=sha256(body);
        int inserted=0;
        try{
            inserted=jdbc.update("""
                insert into document_event_inbox(event_id,consumer,space,event_type,aggregate_id,payload_digest,payload)
                values(?,?,?,?,?,?,?::jsonb) on conflict(event_id) do nothing
                """,java.util.UUID.fromString(eventId),"audit-review",space,eventType,
                java.util.UUID.fromString(aggregate),digest,new String(body,StandardCharsets.UTF_8));
        }catch(DataAccessException failure){
            throw new InternalCallException(400,"VALIDATION","事件字段与 inbox 约束不符");
        }
        if(inserted==1){
            project(space,payload);
            return result("CONSUMED",eventId);
        }
        var digests=jdbc.queryForList("select payload_digest from document_event_inbox where event_id=?::uuid",String.class,eventId);
        if(digests.isEmpty())throw new InternalCallException(409,"DUPLICATE_EVENT","同事件标识已存在但不可读");
        if(!digests.getFirst().equals(digest))
            throw new InternalCallException(409,"DUPLICATE_REQUEST","同事件标识载荷不同，拒绝覆盖");
        project(space,payload);
        return result("DUPLICATE",eventId);
    }

    /**
     * 本地候选投影：只写引用摘要（id/解析状态/来源/空间/提交人），内容与证据仍以 document 为准；
     * 现有合同草稿/复核外键与触发器因此可用，且该写入只发生在 inbox 消费路径。
     */
    private void project(String space,JsonNode payload){
        String candidate=payload.path("candidateId").asText("");
        String sourceHash=payload.path("sourceSha256").asText("");
        if(!candidate.matches("^[0-9a-fA-F-]{36}$")||sourceHash.isBlank())return;
        String actor=payload.path("actor").asText("document");
        if(actor.isBlank()||actor.length()>80)actor="document";
        String parseStatus=payload.path("parseStatus").asText("READY");
        if(!java.util.Set.of("READY","LEGACY","FAILED").contains(parseStatus))parseStatus="READY";
        String sourceKind=payload.path("sourceKind").asText("PDF");
        if(!java.util.Set.of("PDF","DOCX","IMAGE").contains(sourceKind))sourceKind="PDF";
        String purpose="BILL".equals(payload.path("purpose").asText(""))?"BILL":"CONTRACT";
        jdbc.update("""
            insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,
             source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose)
            values(?,?,?,?,'','{}'::jsonb,'document','handoff-1',null,null,?,'','{}'::jsonb,?,?)
            on conflict(space,id) do nothing
            """,java.util.UUID.fromString(candidate),space,actor,sourceHash,parseStatus,sourceKind,purpose);
    }

    /** 宿主可见性只来自已消费事件：没有交接记录就不得把候选当作可确认。 */
    public boolean delivered(String space,String candidateId){
        return !jdbc.queryForList("select 1 from document_event_inbox where space=? and payload->'payload'->>'candidateId'=?",
            Integer.class,space,candidateId).isEmpty();
    }
    public String sourceCandidate(String space,String sourceDocumentId){
        var rows=jdbc.queryForList("""
            select payload->'payload'->>'candidateId' from document_event_inbox
             where space=? and payload->'payload'->>'sourceDocumentId'=? order by received_at desc limit 1
            """,String.class,space,sourceDocumentId);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private static Map<String,Object> result(String status,String eventId){
        var out=new LinkedHashMap<String,Object>();
        out.put("status",status);out.put("eventId",eventId);
        return out;
    }
    private String hmac(byte[] body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        }catch(Exception failure){throw new IllegalStateException("无法计算事件签名",failure);}
    }
    private static String sha256(byte[] body){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch(Exception failure){throw new IllegalStateException("无法计算事件摘要",failure);}
    }
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(java.util.Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw new InternalCallException(401,"UNAUTHENTICATED","事件签名缺失");
        return value;
    }
}
