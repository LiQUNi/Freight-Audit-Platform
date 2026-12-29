package com.example.freightaudit.audit.ingestion;

import static com.example.freightaudit.audit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import com.example.freightaudit.audit.reconciliation.AuditResult;
import com.example.freightaudit.audit.reconciliation.TrackingId;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.dao.EmptyResultDataAccessException;

@Repository
public class AuditStore {
    private final JdbcTemplate jdbc;
    private final ObservationRegistry observations;
    private final AuditQueryMapper queries;
    private final com.example.freightaudit.audit.ingestion.mapper.ImportMapper imports;
    private final com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs;
    public AuditStore(JdbcTemplate jdbc,ObservationRegistry observations,AuditQueryMapper queries,
            com.example.freightaudit.audit.ingestion.mapper.ImportMapper imports,
            com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs) {
        this.jdbc=jdbc;this.observations=observations;this.queries=queries;this.imports=imports;this.runs=runs;
    }
    public JdbcTemplate jdbc() { return jdbc; }
    /** 只使用已复核身份（信封复核后的线程绑定）或已登记的后台租户；没有回退来源。 */
    public String space() {
        var bound=com.example.freightaudit.audit.security.IdentityContext.current();
        if(bound!=null&&!bound.space().isBlank())return bound.space();
        if(workerSpace.get()!=null)return workerSpace.get();
        throw new com.example.freightaudit.audit.security.AccessDeniedException("缺少已验证的租户上下文");
    }
    public <T> T scheduledSpace(String space,java.util.function.Supplier<T> action) {
        String prior=workerSpace.get();
        try {workerSpace.set(space);return com.example.freightaudit.audit.security.TenantDataSource.inWorker(space,action);}
        finally {if(prior==null)workerSpace.remove();else workerSpace.set(prior);}
    }
    private final ThreadLocal<String> workerSpace=new ThreadLocal<>();
    public void requireRun(UUID run) {
        if(runs.requireRun(space(),run)==null)throw new EmptyResultDataAccessException(1);
    }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    @Transactional
    public UUID importDataset(String payload,String actor) {
        JsonNode node=parse(payload);
        String kind=s(node,"kind");
        if(!Set.of("UPS","PARCEL").contains(kind)) throw new IllegalArgumentException("kind 必须为 UPS 或 PARCEL");
        if(s(node,"name").isBlank()) throw new IllegalArgumentException("必须提供数据集名称");
        if(kind.equals("UPS")&&(!node.path("tables").isObject()||!node.path("seeds").isObject())) throw new IllegalArgumentException("缺少 tables/seeds");
        if(kind.equals("PARCEL")&&(!node.path("shipments").isArray()||!node.path("statements").isArray()||!node.path("contract").isObject())) throw new IllegalArgumentException("缺少运单、账单或合同");
        validate(node,kind);
        String sha=hash(write(node).getBytes(StandardCharsets.UTF_8));
        UUID id=UUID.randomUUID();
        imports.insertDataset(id,s(node,"name"),kind,sha,payload,actor,space());
        String stored=imports.datasetId(kind,sha,space());
        if(stored==null)throw new EmptyResultDataAccessException(1);
        UUID actual=UUID.fromString(stored);
        event(actor,"IMPORT",actual.toString(),Map.of("sha256",sha,"kind",kind));
        return actual;
    }
    private void validate(JsonNode node,String kind) {
        boolean ups=kind.equals("UPS");
        var shipments=ups?node.path("tables").path("raw_wms_package_scans"):node.path("shipments");
        Set<String> ids=new HashSet<>();
        if(shipments.isEmpty())throw new IllegalArgumentException("请提供仓库运单");
        for(var row:shipments) {
            String key=s(row,ups?"tracking_id":"trackingId");
            if(!ids.add(TrackingId.normalize(key)))
                throw new IllegalArgumentException("运单号重复或格式错误："+key);
        }
        if(!ups) {
            var contract=node.path("contract");
            if(!"CNY".equals(s(contract,"currency"))||n(contract,"billingIncrementGrams").intValue()!=500 || n(contract,"volumetricDivisorCm3PerKg").signum()<=0)
                throw new IllegalArgumentException("请检查人民币、500 克计费阶梯和体积除数");
            Set<String> lines=new HashSet<>();
            for(var st:node.path("statements")) for(var line:st.path("lines"))
                if(TrackingId.normalize(s(line,"trackingId")).isEmpty()||!lines.add(s(line,"lineId"))||(n(line,"amountCents").signum()<0)!=s(line,"chargeCode").startsWith("CREDIT:"))
                    throw new IllegalArgumentException("收费行编号重复、运单号无效或金额为负");
        }
    }
    public JsonNode dataset(UUID id) {
        String body=queries.datasetBody(id,space());
        if(body==null)throw new EmptyResultDataAccessException(1);
        return parse(body);
    }
    public List<Map<String,Object>> datasets() {
        return queries.datasets(space());
    }
    public void saveResult(UUID run,AuditResult result) {
        Observation.createNotStarted("audit.persist_result",observations).highCardinalityKeyValue("run.id",run.toString()).observe(()-> {
            jdbc.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id) do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable",
                run,result.trackingId(),result.currency(),result.status(),result.recoverable(),write(result));
        });
    }
    public void saveResults(UUID run,List<AuditResult> results) {
        Observation.createNotStarted("audit.persist_chunk",observations).highCardinalityKeyValue("run.id",run.toString()).observe(()->{
            jdbc.batchUpdate("""
                insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body)
                values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id)
                do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable
                """,results,100,(statement,result)->{
                    statement.setObject(1,run);statement.setString(2,result.trackingId());statement.setString(3,result.currency());
                    statement.setString(4,result.status());statement.setBigDecimal(5,result.recoverable());statement.setString(6,write(result));
                });
        });
    }
    public List<JsonNode> results(UUID run) {
        return queries.resultBodies(run).stream().map(body->parse(body)).toList();
    }
    public JsonNode result(UUID run,String tracking) {
        String body=queries.resultBody(run,tracking);
        if(body==null)throw new EmptyResultDataAccessException(1);
        return parse(body);
    }
    public List<Map<String,Object>> runs() { return queries.runs(space()); }
    public void recoveryEvent(String action,String run,Object detail) {
        jdbc.update("""
            insert into audit_event(actor,action,resource_id,detail,space)
            select 'startup',?,?,?::jsonb,d.space from audit_run r join dataset d on d.id=r.dataset_id where r.id=?::uuid
            """,action,run,write(detail),run);
    }
    public void event(String actor,String action,String resource,Object detail) {
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",actor,action,resource,write(detail),space());
    }
}
