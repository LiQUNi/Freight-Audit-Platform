package com.example.freightaudit.ingestion;

import com.example.freightaudit.ingestion.mapper.QueueMapper;
import com.example.freightaudit.web.ChineseLabels;
import com.example.freightaudit.security.*;
import org.springframework.dao.EmptyResultDataAccessException;

import static com.example.freightaudit.Json.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Repository;

/** One set of filters for pages, totals, charts, exports and approval selection. */
@Repository
public class QueueRepository {
    private final QueueMapper mapper;
    private final TenantTransactions transactions;
    private final ChineseLabels zh;
    private final Clock clock;
    public QueueRepository(QueueMapper mapper,TenantTransactions transactions,ChineseLabels zh,Clock clock){this.mapper=mapper;this.transactions=transactions;this.zh=zh;this.clock=clock;}
    private record Query(String today,String filters,Map<String,Object> params) {}
    private Query query(TenantContext tenant,UUID run,Map<String,String> filters){
        var status=mapper.queueRunStatus(run,tenant.tenant());
        if(status.isEmpty())throw new EmptyResultDataAccessException(1);
        if(!"COMPLETED".equals(status.getFirst()))throw new IllegalStateException("任务尚未发布");
        String today=LocalDate.now(clock).toString();
        var params=new LinkedHashMap<String,Object>();
        StringBuilder out=new StringBuilder();
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> out.append(" and position(upper(").append(bind(params,value)).append(") in upper(tracking_id))>0");
                case "invoice" -> out.append(" and position(upper(").append(bind(params,value)).append(") in upper(queue_invoice))>0");
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ").append(bind(params,value));}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(").append(bind(params,value)).append(" in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=").append(bind(params,value));}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=").append(bind(params,value));}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
        if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
        return new Query(today,out.toString(),params);
    }
    private static String bind(Map<String,Object> params,String value){
        String name="p"+params.size();
        params.put(name,value);
        return "#{params."+name+"}";
    }
    private String reasonLabel(String expression){
        StringBuilder b=new StringBuilder("case ").append(expression);
        for(var entry:ChineseLabels.LABELS.entrySet())b.append(" when '").append(entry.getKey().replace("'","''")).append("' then '").append(entry.getValue().replace("'","''")).append("'");
        return b.append(" else ").append(expression).append(" end").toString();
    }
    private List<JsonNode> rowsInSnapshot(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
        Query q=query(tenant,run,filters);
        // Materialize only page identities; fetch and serialize JSON for visible rows only.
        if(limit!=null&&(offset==null||offset<0||limit<1||limit>200))throw new IllegalArgumentException("分页范围无效");
        var raw=mapper.queueRows(tenant.tenant(),run,q.today(),q.filters(),q.params(),limit,limit==null?null:offset);
        return raw.stream().map(row->{
            var r=object(parse((String)row.get("doc")));
            r.put("invoice",(String)row.get("queue_invoice"));
            r.put("urgency",(String)row.get("urgency"));
            for(String flag:List.of("eligible","sent","bulk"))r.put(flag,Boolean.TRUE.equals(row.get(flag)));
            r.put("revision",Objects.toString(row.get("version"),"-1"));
            r.put("state",zh.label((String)row.get("review_state"))).put("channelName",zh.label(s(r,"channel")));
            r.put("reasons",String.join("、",com.example.freightaudit.Json.rows(r.path("findings")).stream().map(f->zh.label(s(f,"code"))).toList()));
            return (JsonNode)r;
        }).toList();
    }
    public Map<String,Object> page(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
        return transactions.readSnapshot(tenant,()->{
            var list=rowsInSnapshot(tenant,run,filters,offset,limit);
            Query q=query(tenant,run,filters);
            long total=mapper.queueCount(tenant.tenant(),run,q.today(),q.filters(),q.params());
            return Map.of("rows",list.stream().map(r->MAPPER.convertValue(r,Map.class)).toList(),"total",total,"offset",offset,"limit",limit);
        });
    }
    public Map<String,Object> summary(TenantContext tenant,UUID run,Map<String,String> filters,boolean charts){
        return transactions.readSnapshot(tenant,()->{
            Query q=query(tenant,run,filters);
            var total=mapper.queueSummaryTotal(tenant.tenant(),run,q.today(),q.filters(),q.params()).getFirst();
            var currencies=mapper.queueSummaryCurrencies(tenant.tenant(),run,q.today(),q.filters(),q.params());
            var states=mapper.queueSummaryStates(tenant.tenant(),run,q.today(),q.filters(),q.params()).stream().map(zh::label).distinct().toList();
            Map<String,Object> result=new LinkedHashMap<>(total);result.put("currencies",currencies);result.put("states",states);
            if(charts){
                result.put("carriers",mapper.queueChartCarriers(tenant.tenant(),run,q.today(),q.filters(),q.params()));
                result.put("dates",mapper.queueChartDates(tenant.tenant(),run,q.today(),q.filters(),q.params()));
                var reasons=mapper.queueChartReasons(tenant.tenant(),run,q.today(),q.filters(),q.params(),reasonLabel("item->>'code'"));
                result.put("reasons",reasons.stream().map(r->Map.of("value",r.get("reason"),"count",r.get("count"))).toList());
                result.put("statistics",zh.statistics(statistics(tenant,run)));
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
            String summary=statistics(tenant,run);
            return Map.of("rows",list.stream().map(r->{var item=object(r);item.remove("evidence");return MAPPER.convertValue(item,Map.class);}).toList(),"statistics",zh.statistics(summary));
        });
    }
    private String statistics(TenantContext tenant,UUID run){
        var rows=mapper.queueStatistics(run,tenant.tenant());
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return (String)rows.getFirst().get("statistics");
    }
}
