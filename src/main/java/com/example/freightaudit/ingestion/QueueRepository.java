package com.example.freightaudit.ingestion;

import com.example.freightaudit.web.ChineseLabels;
import com.example.freightaudit.security.*;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.example.freightaudit.Json.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Repository;

/** One set of filters for pages, totals, charts, exports and approval selection. */
@Repository
public class QueueRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    private final ChineseLabels zh;
    private final Clock clock;
    public QueueRepository(JdbcTemplate jdbc,TenantTransactions transactions,ChineseLabels zh,Clock clock){this.jdbc=jdbc;this.transactions=transactions;this.zh=zh;this.clock=clock;}
    private record Query(String sql,List<Object> args) {}
    private Query query(TenantContext tenant,UUID run,Map<String,String> filters){
        if(!"COMPLETED".equals(jdbc.queryForObject("select status from audit_run where id=? and space=?",String.class,run,tenant.tenant())))throw new IllegalStateException("任务尚未发布");
        String today=LocalDate.now(clock).toString();
        List<Object> args=new ArrayList<>(List.of(tenant.tenant(),run,tenant.tenant(),today,today));
        String sql="""
            with source as (
              select s.*,c.version,c.status as case_state,
                (k.case_id is not null or coalesce(c.status='DISPUTE_SENT',false)) as sent
              from shipment_result s left join dispute_case c on c.space=s.space and c.run_id=s.run_id and c.tracking_id=s.tracking_id
              left join claim_registration k on k.space=? and k.fingerprint=s.claim_fingerprint
              where s.run_id=? and s.space=?
            ), flags as (
              select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                case when sent then '已登记' when queue_date='' then '待核实'
                  when queue_date::date+30 < ?::date then '已过期'
                  when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
              from source
            ), items as (
              select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                case when sent then '已登记提交' when case_state is not null then '复核中'
                  when eligible then '待复核' else status end as review_state
              from flags
            ) select * from items where true
            """;
        StringBuilder out=new StringBuilder(sql);
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
        if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
        return new Query(out.toString(),args);
    }
    private String reasonLabel(String expression){
        StringBuilder b=new StringBuilder("case ").append(expression);
        for(var entry:ChineseLabels.LABELS.entrySet())b.append(" when '").append(entry.getKey().replace("'","''")).append("' then '").append(entry.getValue().replace("'","''")).append("'");
        return b.append(" else ").append(expression).append(" end").toString();
    }
    private List<JsonNode> rowsInSnapshot(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
        Query q=query(tenant,run,filters);
        List<Object> args=new ArrayList<>(q.args());
        // Materialize only page identities; fetch and serialize JSON for visible rows only.
        String paging="";
        if(limit!=null){if(offset==null||offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");paging=" limit ? offset ?";args.add(limit);args.add(offset);}
        String sql="with picked as materialized (select run_id,tracking_id,queue_invoice,urgency,eligible,sent,bulk,version,review_state from ("+q.sql()+") filtered order by tracking_id"+paging+") select s.queue_body::text as doc,p.* from picked p cross join lateral (select queue_body from shipment_result where run_id=p.run_id and tracking_id=p.tracking_id limit 1) s order by p.tracking_id";
        return jdbc.query(sql,(rs,index)->{
            var r=object(parse(rs.getString("doc")));
            r.put("invoice",rs.getString("queue_invoice")).put("urgency",rs.getString("urgency"));
            for(String flag:List.of("eligible","sent","bulk"))r.put(flag,rs.getBoolean(flag));
            r.put("revision",Objects.toString(rs.getObject("version"),"-1"));
            r.put("state",zh.label(rs.getString("review_state"))).put("channelName",zh.label(s(r,"channel")));
            r.put("reasons",String.join("、",com.example.freightaudit.Json.rows(r.path("findings")).stream().map(f->zh.label(s(f,"code"))).toList()));
            return (JsonNode)r;
        },args.toArray());
    }
    public Map<String,Object> page(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
        return transactions.readSnapshot(tenant,()->{
            var list=rowsInSnapshot(tenant,run,filters,offset,limit);
            Query q=query(tenant,run,filters);
            Long total=jdbc.queryForObject("select count(*) from ("+q.sql()+") f",Long.class,q.args().toArray());
            return Map.of("rows",list.stream().map(r->MAPPER.convertValue(r,Map.class)).toList(),"total",total,"offset",offset,"limit",limit);
        });
    }
    public Map<String,Object> summary(TenantContext tenant,UUID run,Map<String,String> filters,boolean charts){
        return transactions.readSnapshot(tenant,()->{
            Query q=query(tenant,run,filters);String from=" from ("+q.sql()+") f";
            var total=jdbc.queryForMap("select count(*) as total,count(*) filter(where eligible) as pending,count(*) filter(where bulk) as bulk"+from,q.args().toArray());
            var currencies=jdbc.queryForList("select currency,count(*) as count,coalesce(sum(recoverable) filter(where eligible),0) as pending_amount"+from+" group by currency order by currency",q.args().toArray());
            var states=jdbc.queryForList("select distinct review_state"+from+" order by review_state",String.class,q.args().toArray()).stream().map(zh::label).distinct().toList();
            Map<String,Object> result=new LinkedHashMap<>(total);result.put("currencies",currencies);result.put("states",states);
            if(charts){
                result.put("carriers",jdbc.queryForList("select queue_carrier as value,count(*) as count"+from+" where queue_carrier<>'' group by queue_carrier order by queue_carrier",q.args().toArray()));
                result.put("dates",jdbc.queryForList("select queue_date as value,count(*) as count"+from+" where status<>'CLEAN' and queue_date<>'' group by queue_date order by queue_date",q.args().toArray()));
                var reasons=jdbc.queryForList("select reason,count(*) as count from (select "+reasonLabel("item->>'code'")+" as reason"+from+" cross join lateral jsonb_array_elements(queue_body->'findings') item) counts where reason<>'' group by reason order by reason",q.args().toArray());
                result.put("reasons",reasons.stream().map(r->Map.of("value",r.get("reason"),"count",r.get("count"))).toList());
                result.put("statistics",zh.statistics(jdbc.queryForObject("select statistics::text from audit_run where id=? and space=?",String.class,run,tenant.tenant())));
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
            String summary=jdbc.queryForObject("select statistics::text from audit_run where id=? and space=?",String.class,run,tenant.tenant());
            return Map.of("rows",list.stream().map(r->{var item=object(r);item.remove("evidence");return MAPPER.convertValue(item,Map.class);}).toList(),"statistics",zh.statistics(summary));
        });
    }
}
