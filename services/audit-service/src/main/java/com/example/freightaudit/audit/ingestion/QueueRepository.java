package com.example.freightaudit.audit.ingestion;

import com.example.freightaudit.audit.web.ChineseLabels;
import com.example.freightaudit.audit.security.*;
import com.example.freightaudit.audit.ingestion.mapper.QueueQueryMapper;
import org.springframework.dao.EmptyResultDataAccessException;

import static com.example.freightaudit.audit.Json.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Repository;

/** One set of filters for pages, totals, charts, exports and approval selection. */
@Repository
public class QueueRepository {
    private final QueueQueryMapper queries;
    private final TenantTransactions transactions;
    private final ChineseLabels zh;
    private final Clock clock;
    public QueueRepository(QueueQueryMapper queries,TenantTransactions transactions,ChineseLabels zh,Clock clock){
        this.queries=queries;this.transactions=transactions;this.zh=zh;this.clock=clock;
    }
    /** 原 query() 的校验顺序：先确认 run 已发布，再按白名单校验筛选并只保留非空条件。 */
    private Map<String,String> filters(TenantContext tenant,UUID run,Map<String,String> filters){
        String status=queries.runStatus(run,tenant.tenant());
        if(status==null)throw new EmptyResultDataAccessException(1);
        if(!"COMPLETED".equals(status))throw new IllegalStateException("任务尚未发布");
        Map<String,String> out=new HashMap<>();
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            if(key.equals("from")||key.equals("to")){
                try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}
            }
            out.put(key,value);
        }
        if("pending".equals(filters.get("scope")))out.put("pending","1");
        if("proof".equals(filters.get("scope")))out.put("proof","1");
        return out;
    }
    private List<JsonNode> rowsInSnapshot(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
        Map<String,String> normalized=filters(tenant,run,filters);
        if(limit!=null&&(offset==null||offset<0||limit<1||limit>200))throw new IllegalArgumentException("分页范围无效");
        String today=LocalDate.now(clock).toString();
        var rows=queries.rowsInSnapshot(run,tenant.tenant(),today,normalized,limit,limit==null?null:offset);
        var out=new ArrayList<JsonNode>(rows.size());
        for(var row:rows){
            var r=object(parse((String)row.get("doc")));
            r.put("invoice",(String)row.get("queue_invoice")).put("urgency",(String)row.get("urgency"));
            for(String flag:List.of("eligible","sent","bulk"))r.put(flag,(Boolean)row.get(flag));
            r.put("revision",Objects.toString(row.get("version"),"-1"));
            r.put("state",zh.label((String)row.get("review_state"))).put("channelName",zh.label(s(r,"channel")));
            r.put("reasons",String.join("、",com.example.freightaudit.audit.Json.rows(r.path("findings")).stream().map(f->zh.label(s(f,"code"))).toList()));
            out.add(r);
        }
        return out;
    }
    public Map<String,Object> page(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
        return transactions.readSnapshot(tenant,()->{
            var list=rowsInSnapshot(tenant,run,filters,offset,limit);
            Map<String,String> normalized=filters(tenant,run,filters);
            String today=LocalDate.now(clock).toString();
            Long total=queries.count(run,tenant.tenant(),today,normalized);
            return Map.of("rows",list.stream().map(r->MAPPER.convertValue(r,Map.class)).toList(),"total",total,"offset",offset,"limit",limit);
        });
    }
    public Map<String,Object> summary(TenantContext tenant,UUID run,Map<String,String> filters,boolean charts){
        return transactions.readSnapshot(tenant,()->{
            Map<String,String> normalized=filters(tenant,run,filters);
            String today=LocalDate.now(clock).toString();
            var total=queries.summaryTotal(run,tenant.tenant(),today,normalized);
            var currencies=queries.summaryCurrencies(run,tenant.tenant(),today,normalized);
            var states=queries.summaryStates(run,tenant.tenant(),today,normalized).stream().map(zh::label).distinct().toList();
            Map<String,Object> result=new LinkedHashMap<>(total);result.put("currencies",currencies);result.put("states",states);
            if(charts){
                result.put("carriers",queries.summaryCarriers(run,tenant.tenant(),today,normalized));
                result.put("dates",queries.summaryDates(run,tenant.tenant(),today,normalized));
                var reasons=queries.summaryReasons(run,tenant.tenant(),today,normalized);
                result.put("reasons",reasons.stream().map(r->Map.of("value",r.get("reason"),"count",r.get("count"))).toList());
                result.put("statistics",zh.statistics(queries.statistics(run,tenant.tenant())));
            }
            return result;
        });
    }

    public List<JsonNode> rows(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
        return transactions.readSnapshot(tenant,()->rowsInSnapshot(tenant,run,filters,offset,limit));
    }
    public Map<String,Object> legacy(TenantContext tenant,UUID run,Map<String,String> filters){
        return transactions.readSnapshot(tenant,()->{
            var list=rowsInSnapshot(tenant,run,filters,null,null);
            String summary=queries.statistics(run,tenant.tenant());
            return Map.of("rows",list.stream().map(r->{var item=object(r);item.remove("evidence");return MAPPER.convertValue(item,Map.class);}).toList(),"statistics",zh.statistics(summary));
        });
    }
}
