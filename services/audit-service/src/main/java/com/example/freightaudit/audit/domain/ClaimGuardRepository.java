package com.example.freightaudit.audit.domain;

import static com.example.freightaudit.audit.Json.write;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.domain.mapper.ClaimGuardMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantScope;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/**
 * FIN 索赔准入（04-B）。线性化点=同收费行行锁 + source_claim_guard 唯一约束：
 * 1) acquire 校验已发布 run/评估/稳定收费行/无待调整，写入或复用 ACTIVE guard；
 * 2) dispute 在本地事务用同一 claimKey 完成 confirmed_difference/allocation 与建案；
 * 3) bind 将 guard 置 BOUND（不再自动过期）；
 * 4) 案件取消时 release；过期只作用于未绑定的 ACTIVE。
 * 本表不是金额账本：金额上限仍由 dispute 的 confirmed_difference/case_allocation 计算。
 */
@Repository
public class ClaimGuardRepository {
    private static final DateTimeFormatter ISO=DateTimeFormatter.ISO_INSTANT;
    private final ClaimGuardMapper guards;
    private final AuditEventMapper events;
    private final TenantScope scope;
    private final int ttlSeconds;

    public ClaimGuardRepository(ClaimGuardMapper guards,AuditEventMapper events,TenantScope scope,
            @Value("${audit.claim.ttl-seconds:120}") int ttlSeconds){
        this.guards=guards;this.events=events;this.scope=scope;this.ttlSeconds=ttlSeconds;
    }

    /** 准入请求；claimKey 覆盖 space+chargeLine+obligation（调用方生成，服务端只校验稳定与唯一）。 */
    public record ClaimRequest(String claimKey,String chargeLineId,String obligationKey,String assessmentId,
            String publishedRunId,String currency,BigDecimal difference,Long expectedSourceVersion){
        public static ClaimRequest parse(JsonNode body){
            if(body==null||!body.isObject())throw AuditApiException.validation("请求体必须是 JSON 对象");
            String claimKey=text(body,"claimKey"),line=text(body,"chargeLineId"),obligation=text(body,"obligationKey");
            String assessment=text(body,"assessmentId"),run=text(body,"publishedRunId"),currency=text(body,"currency");
            if(claimKey.length()<8||claimKey.length()>160||!claimKey.matches("^[A-Za-z0-9:_\\-]+$"))
                throw AuditApiException.validation("claimKey 无效（应为稳定的 sha256:<hex> 形式）");
            if(obligation.isBlank()||obligation.length()>80)throw AuditApiException.validation("obligationKey 无效");
            if(!currency.matches("^[A-Z]{3}$"))throw AuditApiException.validation("币种无效");
            requireUuid(line,"chargeLineId");requireUuid(assessment,"assessmentId");requireUuid(run,"publishedRunId");
            BigDecimal difference;
            try{difference=new BigDecimal(text(body,"difference"));}
            catch(NumberFormatException failure){throw AuditApiException.validation("difference 不是有效金额");}
            if(difference.scale()>2||difference.precision()>18)throw AuditApiException.validation("difference 精度无效");
            Long version=null;
            if(body.hasNonNull("expectedSourceVersion")){
                if(!body.path("expectedSourceVersion").canConvertToLong())
                    throw AuditApiException.validation("expectedSourceVersion 必须是整数");
                version=body.path("expectedSourceVersion").asLong();
            }
            return new ClaimRequest(claimKey,line,obligation,assessment,run,currency,difference,version);
        }
        private static void requireUuid(String value,String field){
            try{UUID.fromString(value);}catch(RuntimeException failure){throw AuditApiException.validation(field+" 不是有效标识");}
        }
        private static String text(JsonNode body,String key){return body.path(key).asText("");}
    }

    public Map<String,Object> acquire(TenantContext tenant,ClaimRequest request){
        return scope.write(tenant,()->{
            sourceFor(tenant,request);
            UUID line=UUID.fromString(request.chargeLineId());
            // 先与源变更串行化，再读取权威版本/待调整：避免“读到旧版本后写入”的窗口。
            lockLine(tenant,line);
            long version=currentVersion(tenant,line);
            requireNoPendingAdjustment(tenant,line);
            // 过期只作用于未绑定 ACTIVE；BOUND 永不因过期被释放。
            guards.expireForObligation(tenant.space(),line,request.obligationKey());
            var existing=guard(tenant,line,request.obligationKey(),true);
            if(existing!=null){
                String state=String.valueOf(existing.get("state"));
                boolean sameClaim=request.claimKey().equals(existing.get("claim_key"));
                if(("ACTIVE".equals(state)||"BOUND".equals(state))&&sameClaim){
                    event(tenant,"CLAIM_RETRIED",request.claimKey(),
                        Map.of("line",line.toString(),"obligation",request.obligationKey(),"state",state));
                    return allow(existing,version,request.claimKey());
                }
                if("ACTIVE".equals(state)||"BOUND".equals(state))
                    throw AuditApiException.held("该收费义务已有生效中的索赔准入（state="+state+"）");
            }
            if(request.expectedSourceVersion()!=null&&request.expectedSourceVersion()!=version)
                throw AuditApiException.versionConflict(version);
            Instant expires=Instant.now().plusSeconds(ttlSeconds);
            String token="g:"+UUID.randomUUID().toString().replace("-","");
            if(existing==null){
                guards.insertGuard(tenant.space(),line,request.obligationKey(),request.claimKey(),token,version,
                    OffsetDateTime.ofInstant(expires,ZoneOffset.UTC));
            }else{
                guards.reactivateGuard(tenant.space(),line,request.obligationKey(),request.claimKey(),token,version,
                    OffsetDateTime.ofInstant(expires,ZoneOffset.UTC));
            }
            event(tenant,"CLAIM_ACQUIRED",request.claimKey(),
                Map.of("line",line.toString(),"obligation",request.obligationKey(),"sourceVersion",version,
                    "assessment",request.assessmentId()));
            return result("ALLOW","ACTIVE",request.claimKey(),token,version,expires,null);
        });
    }

    public Map<String,Object> bind(TenantContext tenant,String claimKey,UUID caseId,UUID allocationId){
        return scope.write(tenant,()->{
            var probe=byClaim(tenant,claimKey,false);
            if(probe==null)throw AuditApiException.notFound("索赔准入不存在");
            UUID line=uuidOf(probe.get("charge_line_id"));
            // 与 acquire/源变更保持同一加锁顺序（先收费行后许可），避免交叉等待。
            lockLine(tenant,line);
            var guard=byClaim(tenant,claimKey,true);
            if(guard==null)throw AuditApiException.notFound("索赔准入不存在");
            long version=currentVersion(tenant,line);
            String state=String.valueOf(guard.get("state"));
            if("BOUND".equals(state)){
                if(caseId.equals(guard.get("bound_case_id")))return allow(guard,version,claimKey);
                throw AuditApiException.held("该义务已绑定其他案件");
            }
            if(!"ACTIVE".equals(state))throw AuditApiException.inactive("许可已释放或过期，请重新取得资格");
            if(((Number)guard.get("source_version")).longValue()!=version)
                throw AuditApiException.versionConflict(version);
            guards.bind(tenant.space(),claimKey,caseId,allocationId);
            event(tenant,"CLAIM_BOUND",claimKey,Map.of("case",caseId.toString(),
                "allocation",allocationId==null?"":allocationId.toString(),"sourceVersion",version));
            var updated=byClaim(tenant,claimKey,false);
            return allow(updated,version,claimKey);
        });
    }

    public Map<String,Object> release(TenantContext tenant,String claimKey,String reason){
        return scope.write(tenant,()->{
            var guard=byClaim(tenant,claimKey,true);
            if(guard==null)throw AuditApiException.notFound("索赔准入不存在");
            String state=String.valueOf(guard.get("state"));
            if("RELEASED".equals(state))return result("RELEASED","RELEASED",claimKey,
                String.valueOf(guard.get("guard_token")),((Number)guard.get("source_version")).longValue(),
                instant(guard.get("expires_at")),uuidOf(guard.get("bound_case_id")));
            String clean=reason==null?"":reason.strip();
            if(clean.length()>200)throw AuditApiException.validation("释放原因不能超过 200 字");
            if("BOUND".equals(state)&&clean.isBlank())
                throw AuditApiException.validation("释放已绑定许可必须填写原因（案件取消）");
            guards.release(tenant.space(),claimKey,clean.isBlank()?null:clean);
            event(tenant,"CLAIM_RELEASED",claimKey,Map.of("prior",state,"reason",clean));
            return result("RELEASED","RELEASED",claimKey,String.valueOf(guard.get("guard_token")),
                ((Number)guard.get("source_version")).longValue(),instant(guard.get("expires_at")),null);
        });
    }

    public Map<String,Object> query(TenantContext tenant,String claimKey){
        return scope.write(tenant,()->{
            var guard=byClaim(tenant,claimKey,true);
            if(guard==null)throw AuditApiException.notFound("索赔准入不存在");
            if("ACTIVE".equals(guard.get("state"))&&instant(guard.get("expires_at")).isBefore(Instant.now())){
                guards.expireClaim(tenant.space(),claimKey);
                guard=byClaim(tenant,claimKey,false);
            }
            String state=String.valueOf(guard.get("state"));
            return result(state,"ACTIVE".equals(state)?"ACTIVE":state,claimKey,
                String.valueOf(guard.get("guard_token")),((Number)guard.get("source_version")).longValue(),
                instant(guard.get("expires_at")),uuidOf(guard.get("bound_case_id")));
        });
    }

    /* ---------- dispute 只读来源快照（05-B） ---------- */

    /**
     * 稳定收费身份 + 已发布评估快照：只返回事实，不做资格裁决（裁决在 acquire）。
     * dispute 在本地事务内把该快照写成差额/案件列，之后不再 JOIN 本库。
     */
    public Map<String,Object> assessmentSnapshot(TenantContext tenant,UUID assessmentId){
        return scope.read(tenant,()->{
            var row=guards.assessmentSnapshot(tenant.space(),assessmentId);
            if(row==null)throw AuditApiException.notFound("评估或来源收费不可见");
            var out=new LinkedHashMap<String,Object>();
            out.put("schemaVersion","1.0");
            out.put("assessmentId",String.valueOf(row.get("assessment_id")));
            out.put("runId",String.valueOf(row.get("run_id")));
            out.put("runStatus",String.valueOf(row.get("run_status")));
            out.put("chargeLineId",String.valueOf(row.get("charge_line_id")));
            out.put("identityStatus",String.valueOf(row.get("identity_status")));
            out.put("sourceVersion",((Number)row.get("source_version")).longValue());
            out.put("chargeRevisionId",row.get("charge_revision_id")==null?null:String.valueOf(row.get("charge_revision_id")));
            out.put("revision",row.get("revision"));
            out.put("feeCode",row.get("fee_code")==null?"":String.valueOf(row.get("fee_code")));
            out.put("originalAmount",amount(row.get("original_amount")));
            out.put("originalTracking",row.get("original_tracking")==null?"":String.valueOf(row.get("original_tracking")));
            out.put("shipmentId",row.get("shipment_id")==null?null:String.valueOf(row.get("shipment_id")));
            out.put("trackingNormalized",row.get("tracking_normalized")==null?"":String.valueOf(row.get("tracking_normalized")));
            out.put("externalLineId",row.get("external_line_id")==null?"":String.valueOf(row.get("external_line_id")));
            out.put("statementNumber",row.get("statement_number")==null?"":String.valueOf(row.get("statement_number")));
            out.put("difference",amount(row.get("difference")));
            out.put("currency",String.valueOf(row.get("currency")));
            out.put("calculationState",String.valueOf(row.get("calculation_state")));
            out.put("quality",String.valueOf(row.get("quality")));
            out.put("eligibility",String.valueOf(row.get("eligibility")));
            Object expected=row.get("expected_charge_id");
            out.put("expectedChargeId",expected==null?null:String.valueOf(expected));
            out.put("obligationKey",expected==null?"DUPLICATE":String.valueOf(expected));
            return out;
        });
    }

    /** LEGACY 结果快照：run 状态、可申诉金额/币种、质量问题、登记指纹（同 body 的 sha256）。 */
    public Map<String,Object> resultSnapshot(TenantContext tenant,UUID run,String tracking){
        return scope.read(tenant,()->{
            var row=guards.resultSnapshot(tenant.space(),run,tracking);
            if(row==null)throw AuditApiException.notFound("运单结果不可见");
            String fingerprint=String.valueOf(row.get("claim_fingerprint"));
            var out=new LinkedHashMap<String,Object>();
            out.put("schemaVersion","1.0");
            out.put("runId",run.toString());
            out.put("tracking",tracking);
            out.put("runStatus",String.valueOf(row.get("run_status")));
            out.put("resultStatus",String.valueOf(row.get("result_status")));
            out.put("recoverable",amount(row.get("recoverable")));
            out.put("currency",String.valueOf(row.get("currency")));
            out.put("claimFingerprint",fingerprint);
            out.put("evidenceDigest",fingerprint);
            out.put("qualityIssues",Json.parse(String.valueOf(row.get("quality_issues"))));
            return out;
        });
    }

    /**
     * 可建案收费行分页：只给评估/收费/交运事实，额度（已确认、已占用）由 dispute 本地计算。
     * 与宿主旧口径一致：取该输入修订最新一个 COMPLETED 批次，按运单号分页后取 ELIGIBLE 行。
     */
    public Map<String,Object> eligibilityPage(TenantContext tenant,UUID input,int offset,int limit){
        return scope.read(tenant,()->{
            UUID run=guards.latestCompletedRun(tenant.space(),input);
            var out=new LinkedHashMap<String,Object>();
            out.put("schemaVersion","1.0");
            out.put("inputRevisionId",input.toString());
            if(run==null){
                out.put("rows",List.of());
                return out;
            }
            var rows=guards.eligibilityRows(tenant.space(),run,input,limit,offset);
            var items=new java.util.ArrayList<Map<String,Object>>();
            for(var row:rows){
                var item=new LinkedHashMap<String,Object>();
                item.put("assessmentId",String.valueOf(row.get("assessment_id")));
                item.put("runId",String.valueOf(row.get("run_id")));
                item.put("chargeLineId",String.valueOf(row.get("charge_line_id")));
                item.put("chargeRevisionId",row.get("charge_revision_id")==null?null:String.valueOf(row.get("charge_revision_id")));
                item.put("difference",amount(row.get("difference")));
                item.put("currency",String.valueOf(row.get("currency")));
                Object expected=row.get("expected_charge_id");
                item.put("expectedChargeId",expected==null?null:String.valueOf(expected));
                item.put("obligationKey",expected==null?"DUPLICATE":String.valueOf(expected));
                item.put("feeCode",row.get("fee_code")==null?"":String.valueOf(row.get("fee_code")));
                item.put("originalAmount",amount(row.get("original_amount")));
                item.put("originalTracking",row.get("original_tracking")==null?"":String.valueOf(row.get("original_tracking")));
                item.put("shipmentId",row.get("shipment_id")==null?null:String.valueOf(row.get("shipment_id")));
                item.put("trackingNormalized",row.get("tracking_normalized")==null?"":String.valueOf(row.get("tracking_normalized")));
                item.put("externalLineId",row.get("external_line_id")==null?"":String.valueOf(row.get("external_line_id")));
                item.put("statementNumber",row.get("statement_number")==null?"":String.valueOf(row.get("statement_number")));
                items.add(item);
            }
            out.put("rows",items);
            return out;
        });
    }

    private static String amount(Object value){
        if(value==null)return null;
        return value instanceof BigDecimal decimal?decimal.toPlainString():new BigDecimal(value.toString()).toPlainString();
    }

    /* ---------- helpers ---------- */

    private Map<String,Object> sourceFor(TenantContext tenant,ClaimRequest request){
        var source=guards.sourceFor(tenant.space(),UUID.fromString(request.assessmentId()));
        if(source==null)throw AuditApiException.notFound("评估或来源收费不可见");
        if(!"COMPLETED".equals(source.get("run_status")))throw AuditApiException.notEligible("复算批次尚未完成，不能建案");
        if(!"RATED".equals(source.get("calculation_state"))||!"VALID".equals(source.get("quality"))
                ||!"ELIGIBLE".equals(source.get("eligibility")))
            throw AuditApiException.notEligible("该差额尚未确认可申诉，请先在复算页面补证或复核");
        if(!request.chargeLineId().equals(String.valueOf(source.get("charge_line_id"))))
            throw AuditApiException.notEligible("评估不属于请求的稳定收费行");
        if(!request.publishedRunId().equals(String.valueOf(source.get("run_id"))))
            throw AuditApiException.notEligible("评估不属于请求的已发布批次");
        if(!"CONFIRMED".equals(source.get("identity_status")))
            throw AuditApiException.notEligible("收费行身份未确认，请先人工关联旧案或补齐来源");
        if(!"CNY".equals(source.get("currency"))||!request.currency().equals(String.valueOf(source.get("currency"))))
            throw AuditApiException.notEligible("本轮新关系案件仅支持人民币");
        BigDecimal difference=source.get("difference") instanceof BigDecimal value?value:new BigDecimal(String.valueOf(source.get("difference")));
        if(difference.signum()<=0)throw AuditApiException.notEligible("该差额没有可申诉金额");
        if(request.difference().compareTo(difference)!=0)
            throw AuditApiException.notEligible("请求差额与已发布评估不一致，请刷新后重试");
        return source;
    }
    private void requireNoPendingAdjustment(TenantContext tenant,UUID line){
        int pending=guards.pendingAdjustments(tenant.space(),line);
        if(pending>0)throw AuditApiException.notEligible("该收费存在未关联的补收/冲销，请先在复算页面处理");
    }
    private void lockLine(TenantContext tenant,UUID line){
        if(guards.lockLine(tenant.space(),line)==null)throw AuditApiException.notFound("稳定收费行不可见");
    }
    private long currentVersion(TenantContext tenant,UUID line){
        return guards.sourceVersion(tenant.space(),line);
    }
    private Map<String,Object> guard(TenantContext tenant,UUID line,String obligation,boolean lock){
        return lock?guards.lockGuardForLine(tenant.space(),line,obligation)
            :guards.guardForLine(tenant.space(),line,obligation);
    }
    private Map<String,Object> byClaim(TenantContext tenant,String claimKey,boolean lock){
        return lock?guards.lockGuardByClaim(tenant.space(),claimKey):guards.guardByClaim(tenant.space(),claimKey);
    }
    private Map<String,Object> allow(Map<String,Object> guard,long version,String claimKey){
        String state=String.valueOf(guard.get("state"));
        return result("ALLOW",state,claimKey,String.valueOf(guard.get("guard_token")),version,
            instant(guard.get("expires_at")),uuidOf(guard.get("bound_case_id")));
    }
    private Map<String,Object> result(String decision,String state,String claimKey,String token,long version,
            Instant expires,UUID boundCase){
        var out=new LinkedHashMap<String,Object>();
        out.put("schemaVersion","1.0");
        out.put("decision",decision);
        out.put("state",state);
        out.put("claimKey",claimKey);
        out.put("guardToken",token);
        out.put("sourceVersion",version);
        out.put("expiresAt",ISO.format(expires));
        out.put("boundCaseId",boundCase==null?null:boundCase.toString());
        return out;
    }
    private static UUID uuidOf(Object value){
        if(value==null)return null;
        return value instanceof UUID id?id:UUID.fromString(String.valueOf(value));
    }
    private static Instant instant(Object value){
        if(value instanceof OffsetDateTime offset)return offset.toInstant();
        if(value instanceof java.sql.Timestamp stamp)return stamp.toInstant();
        return Instant.parse(String.valueOf(value));
    }
    private void event(TenantContext tenant,String action,String resource,Object detail){
        events.insert(tenant.space(),tenant.actor(),action,resource,write(detail));
    }
}
