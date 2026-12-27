package com.example.freightaudit.dispute;

import com.example.freightaudit.Json;
import com.example.freightaudit.disputeremote.DisputeDeniedException;
import com.example.freightaudit.disputeremote.DisputeReplies;
import com.example.freightaudit.disputeremote.DisputeServiceClient;
import com.example.freightaudit.disputeremote.DisputeUnavailableException;
import com.example.freightaudit.security.TenantAccess;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * V3-05-C：dispute 远程动作与只读组合。
 * 只在 dispute 库写资金事实；本类不复制金额判断，也不在宿主构造案件状态。
 * 远程未启用时由调用方走原有本地路径（回退演练用），不做双写。
 */
@Component
public class DisputeRemote {
    private final DisputeServiceClient client;
    private final DisputeReplies replies;
    private final TenantAccess access;
    public DisputeRemote(DisputeServiceClient client,DisputeReplies replies,TenantAccess access){
        this.client=client;this.replies=replies;this.access=access;
    }

    public boolean enabled(){return client.enabled();}

    /* ---------- 关系案件 ---------- */

    public List<Map<String,Object>> cases(){
        requireEnabled();
        return replies.list(client.cases(access.current()));
    }
    public Map<String,Object> search(CaseSearchQuery filter){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("status",filter.status());body.put("source",filter.source());
        body.put("tracking",filter.tracking());body.put("q",filter.title());
        body.put("updatedFrom",filter.updatedFrom()==null?null:filter.updatedFrom().toString());
        body.put("updatedTo",filter.updatedTo()==null?null:filter.updatedTo().toString());
        body.put("offset",filter.offset());body.put("limit",filter.limit());
        return replies.object(client.search(access.current(),Json.write(body)));
    }
    public List<Map<String,Object>> eligible(UUID input,int offset,int limit){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("inputRevisionId",input.toString());body.put("offset",offset);body.put("limit",limit);
        return replies.list(client.eligible(access.current(),Json.write(body)));
    }
    public Map<String,Object> detail(UUID id){
        requireEnabled();
        return replies.object(client.detail(access.current(),id));
    }
    public Map<String,Object> create(UUID assessment,BigDecimal amount,String title,String reason){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("assessmentId",assessment.toString());body.put("amount",amount);
        body.put("title",title);body.put("reason",reason);
        return replies.object(client.create(access.current(),Json.write(body)));
    }
    public Map<String,Object> update(UUID id,long version,BigDecimal amount,String title,String reason){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("version",version);body.put("amount",amount);body.put("title",title);body.put("reason",reason);
        return replies.object(client.update(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> submit(UUID id,long version){
        requireEnabled();
        replies.done(client.submit(access.current(),id,Json.write(Map.of("version",version))));
        return Map.of("ok",true);
    }
    public Map<String,Object> returnCase(UUID id,long version,String reason){
        requireEnabled();
        replies.done(client.returnCase(access.current(),id,Json.write(Map.of("version",version,"reason",reason))));
        return Map.of("ok",true);
    }
    public Map<String,Object> approve(UUID id,long version){
        requireEnabled();
        replies.done(client.approve(access.current(),id,Json.write(Map.of("version",version))));
        return Map.of("ok",true);
    }
    public Map<String,Object> reopenApproval(UUID id,long version,String reason){
        requireEnabled();
        replies.done(client.reopen(access.current(),id,Json.write(Map.of("version",version,"reason",reason))));
        return Map.of("ok",true);
    }
    public Map<String,Object> register(UUID id,long version,String reference){
        requireEnabled();
        replies.done(client.register(access.current(),id,Json.write(Map.of("version",version,"reference",reference))));
        return Map.of("ok",true);
    }
    public Map<String,Object> cancel(UUID id,long version,String reason){
        requireEnabled();
        replies.done(client.cancel(access.current(),id,Json.write(Map.of("version",version,"reason",reason))));
        return Map.of("ok",true);
    }
    public Map<String,Object> decision(UUID id,String reference,BigDecimal accepted,String note){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("reference",reference);body.put("accepted",accepted);body.put("note",note);
        return replies.object(client.decision(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> payment(UUID id,String reference,BigDecimal amount,String note){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("reference",reference);body.put("amount",amount);body.put("note",note);
        return replies.object(client.payment(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> reverse(UUID id,UUID entry,String reference,BigDecimal amount,String note){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("entry",entry.toString());body.put("reference",reference);
        body.put("amount",amount);body.put("note",note);
        return replies.object(client.reverse(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> close(UUID id,long version,String reason){
        requireEnabled();
        replies.done(client.close(access.current(),id,Json.write(Map.of("version",version,"reason",reason))));
        return Map.of("ok",true);
    }

    /* ---------- 兼容核销 ---------- */

    public Map<String,Object> balances(){
        requireEnabled();
        return replies.object(client.balances(access.current()));
    }
    public Map<String,Object> recoveryReturn(UUID id,long version,String reason){
        requireEnabled();
        return replies.object(client.returnDraft(access.current(),id,Json.write(Map.of("version",version,"reason",reason))));
    }
    public Map<String,Object> recoveryDecision(UUID id,String currency,String reference,BigDecimal amount,String note){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("currency",currency);body.put("reference",reference);body.put("amount",amount);body.put("note",note);
        return replies.object(client.recoveryDecision(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> recoveryPayment(UUID id,String currency,String reference,BigDecimal amount,
            String note,UUID reverse){
        requireEnabled();
        var body=new LinkedHashMap<String,Object>();
        body.put("currency",currency);body.put("reference",reference);body.put("amount",amount);body.put("note",note);
        body.put("reverse",reverse==null?null:reverse.toString());
        return replies.object(client.recoveryPayment(access.current(),id,Json.write(body)));
    }
    public Map<String,Object> importPayments(UUID id,List<RecoveryApplicationService.Payment> rows){
        requireEnabled();
        var mapped=new java.util.ArrayList<Map<String,Object>>();
        for(var row:rows)mapped.add(Map.of("currency",row.currency(),"reference",row.reference(),
            "amount",row.amount(),"note",row.note()));
        return replies.object(client.importPayments(access.current(),id,Json.write(Map.of("rows",mapped))));
    }

    /* ---------- LEGACY 案件 ---------- */

    public Map<String,Object> openLegacy(UUID run,String tracking){
        requireEnabled();
        return replies.object(client.legacyOpen(access.current(),run,tracking));
    }
    public void editLegacy(UUID id,long version,String draft){
        requireEnabled();
        replies.done(client.legacyEdit(access.current(),id,Json.write(Map.of("version",version,"draft",draft))));
    }
    public void submitLegacy(UUID id,long version){
        requireEnabled();
        replies.done(client.legacySubmit(access.current(),id,Json.write(Map.of("version",version))));
    }
    public Map<String,Object> letterData(UUID id){
        requireEnabled();
        return replies.object(client.letterData(access.current(),id));
    }

    /* ---------- 只读组合 ---------- */

    @SuppressWarnings("unchecked")
    public Map<String,Object> caseRecord(UUID run,String tracking){
        requireEnabled();
        Object record=replies.object(client.byShipment(access.current(),run,tracking)).get("case");
        return record instanceof Map<?,?> map?new LinkedHashMap<>((Map<String,Object>)map):null;
    }
    public boolean prior(UUID run,String tracking){
        requireEnabled();
        return Boolean.TRUE.equals(replies.object(client.prior(access.current(),run,tracking)).get("prior"));
    }
    public List<Map<String,Object>> runCases(UUID run){
        requireEnabled();
        Object rows=replies.object(client.runCases(access.current(),run)).get("cases");
        if(!(rows instanceof List<?> list))return List.of();
        @SuppressWarnings("unchecked")
        var mapped=(List<Map<String,Object>>)list;
        return mapped;
    }

    private void requireEnabled(){
        if(!enabled())throw new DisputeUnavailableException("dispute 远程访问未启用或未配置");
    }
    /** 供调用方判断远程拒绝的错误类型（保留原状态码）。 */
    public static boolean deniedByRemote(RuntimeException failure){
        return failure instanceof DisputeDeniedException;
    }
}
