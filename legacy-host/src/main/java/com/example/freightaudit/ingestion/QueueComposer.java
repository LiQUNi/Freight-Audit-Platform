package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;

import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.security.TenantContext;
import com.example.freightaudit.web.ChineseLabels;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * V3-04-C5：队列/工作台的宿主组合层。
 * audit 只输出本域结果快照（不含案件状态）；宿主在同一请求内读取本地案件与登记，
 * 叠加 sent/case_state/revision 并重算 eligible/bulk/urgency/review_state。
 * audit 不可达时向上抛出 503，禁止返回不带案件叠加或陈旧案件状态的页面。
 */
@Component
public class QueueComposer {
    private final AuditServiceClient client;
    private final AuditReplies replies;
    private final JdbcTemplate jdbc;
    private final ChineseLabels zh;
    private final Clock clock;
    private final boolean enabled;
    private final com.example.freightaudit.dispute.DisputeRemote disputeRemote;
    public QueueComposer(AuditServiceClient client,AuditReplies replies,JdbcTemplate jdbc,ChineseLabels zh,Clock clock,
            com.example.freightaudit.dispute.DisputeRemote disputeRemote,
            @Value("${audit.remote.enabled:false}") boolean enabled){
        this.client=client;this.replies=replies;this.jdbc=jdbc;this.zh=zh;this.clock=clock;
        this.disputeRemote=disputeRemote;this.enabled=enabled;
    }
    public boolean remote(){return enabled&&client.enabled();}

    public Map<String,Object> page(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
        if(!remote())throw new IllegalStateException("队列组合需要 audit 远程模式");
        Map<String,String> pushed=pushed(filters);
        boolean local=hasCaseFilter(filters);
        if(local){
            // 案件相关筛选无法在 audit 侧判定：取有界页（≤200）后在宿主按叠加结果过滤。
            var raw=rows(tenant,run,pushed,0,200);
            var composed=apply(tenant,run,raw);
            var filtered=composed.stream().filter(row->matches(row,filters)).toList();
            int from=Math.min(offset,filtered.size()),to=Math.min(from+limit,filtered.size());
            var out=new LinkedHashMap<String,Object>();
            out.put("rows",filtered.subList(from,to));out.put("total",filtered.size());
            out.put("offset",offset);out.put("limit",limit);out.put("caseFiltered",true);
            return out;
        }
        var page=replies.object(client.queue(tenant,run,com.example.freightaudit.Json.write(Map.of("view","page","filters",pushed,
            "offset",offset,"limit",limit))));
        page.put("rows",apply(tenant,run,run(tenant,page.get("rows"))));
        return page;
    }

    public Map<String,Object> summary(TenantContext tenant,UUID run,Map<String,String> filters,boolean charts){
        if(!remote())throw new IllegalStateException("队列组合需要 audit 远程模式");
        return replies.object(client.queue(tenant,run,com.example.freightaudit.Json.write(Map.of("view","summary",
            "filters",pushed(filters),"charts",charts))));
    }

    public List<Map<String,Object>> rows(TenantContext tenant,UUID run,Map<String,String> filters){
        if(!remote())throw new IllegalStateException("队列组合需要 audit 远程模式");
        var raw=rows(tenant,run,pushed(filters),0,200);
        return apply(tenant,run,raw).stream().filter(row->matches(row,filters)).toList();
    }

    public Map<String,Object> legacy(TenantContext tenant,UUID run,Map<String,String> filters){
        if(!remote())throw new IllegalStateException("队列组合需要 audit 远程模式");
        var body=replies.object(client.queue(tenant,run,com.example.freightaudit.Json.write(Map.of("view","legacy","filters",pushed(filters)))));
        body.put("rows",apply(tenant,run,run(tenant,body.get("rows"))).stream().filter(row->matches(row,filters)).toList());
        return body;
    }

    private List<Map<String,Object>> rows(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
        var body=replies.object(client.queue(tenant,run,com.example.freightaudit.Json.write(Map.of("view","page","filters",filters,
            "offset",offset,"limit",limit))));
        return run(tenant,body.get("rows"));
    }

    /** state/scope=pending 依赖案件叠加，不下推给 audit；其余筛选仍在 audit 内完成。 */
    private static Map<String,String> pushed(Map<String,String> filters){
        var out=new LinkedHashMap<>(filters==null?Map.of():filters);
        out.remove("state");
        if("pending".equals(out.get("scope")))out.remove("scope");
        return out;
    }
    private static boolean hasCaseFilter(Map<String,String> filters){
        return filters!=null&&(!Objects.toString(filters.get("state"),"").isBlank()
            ||"pending".equals(filters.get("scope")));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> run(TenantContext tenant,Object rows){
        if(!(rows instanceof List<?> list))return List.of();
        var out=new ArrayList<Map<String,Object>>(list.size());
        for(Object row:list)out.add(new LinkedHashMap<>((Map<String,Object>)row));
        return out;
    }

    /** 读取案件与登记：sent 只来自案件状态或登记引用，不用事件缓存推断；V3-05-C 起来自 dispute。 */
    private Map<String,CaseState> cases(TenantContext tenant,UUID run){
        var out=new HashMap<String,CaseState>();
        if(disputeRemote!=null&&disputeRemote.enabled()){
            for(var row:disputeRemote.runCases(run)){
                out.put(String.valueOf(row.get("tracking_id")),new CaseState(
                    ((Number)row.get("version")).longValue(),String.valueOf(row.get("status")),
                    Boolean.TRUE.equals(row.get("sent"))));
            }
            return out;
        }
        for(var row:jdbc.queryForList("""
            select c.tracking_id,c.version,c.status,
              (k.case_id is not null or c.status='DISPUTE_SENT') as sent
            from dispute_case c
            left join claim_registration k on k.space=c.space and k.case_id=c.id
            where c.space=? and c.run_id=?
            """,tenant.tenant(),run)){
            out.put(String.valueOf(row.get("tracking_id")),new CaseState(
                ((Number)row.get("version")).longValue(),String.valueOf(row.get("status")),
                Boolean.TRUE.equals(row.get("sent"))));
        }
        return out;
    }
    private record CaseState(long version,String status,boolean sent) {}

    private List<Map<String,Object>> apply(TenantContext tenant,UUID run,List<Map<String,Object>> rows){
        if(rows.isEmpty())return rows;
        var cases=cases(tenant,run);
        String today=LocalDate.now(clock).toString();
        var out=new ArrayList<Map<String,Object>>(rows.size());
        for(var source:rows){
            var row=new LinkedHashMap<>(source);
            String tracking=String.valueOf(row.getOrDefault("trackingId",""));
            var state=cases.get(tracking);
            boolean sent=state!=null&&state.sent();
            boolean baseEligible=Boolean.TRUE.equals(row.get("eligible"));
            boolean eligible=baseEligible&&!sent;
            row.put("sent",sent);
            row.put("eligible",eligible);
            row.put("bulk",Boolean.TRUE.equals(row.get("bulk"))&&!sent);
            row.put("revision",state==null?"-1":Long.toString(state.version()));
            if(sent)row.put("urgency","已登记");
            else row.put("urgency",urgency(Objects.toString(row.get("queue_date"),""),today));
            String reviewState=sent?"已登记提交":state!=null?"复核中":eligible?"待复核":Objects.toString(row.get("status"),"");
            row.put("state",zh.label(reviewState));
            row.put("caseState",state==null?null:state.status());
            out.add(row);
        }
        return out;
    }
    private static String urgency(String date,String today){
        if(date==null||date.isBlank())return "待核实";
        LocalDate value;
        try{value=LocalDate.parse(date);}
        catch(RuntimeException invalid){return "待核实";}
        LocalDate now=LocalDate.parse(today);
        if(value.plusDays(30).isBefore(now))return "已过期";
        if(!value.plusDays(30).isAfter(now.plusDays(7)))return "即将到期";
        return "有效期内";
    }
    /** 叠加后的本地筛选（state 使用中文标签，与 audit/宿主既有口径一致）。 */
    private boolean matches(Map<String,Object> row,Map<String,String> filters){
        if(filters==null)return true;
        String state=Objects.toString(filters.get("state"),"");
        if(!state.isBlank()&&!state.equals(Objects.toString(row.get("state"),"")))return false;
        if("pending".equals(filters.get("scope"))&&!Boolean.TRUE.equals(row.get("eligible")))return false;
        return true;
    }

}
