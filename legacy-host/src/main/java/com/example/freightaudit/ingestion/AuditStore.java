package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.mapper.AuditStoreMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import com.example.freightaudit.reconciliation.AuditResult;
import com.example.freightaudit.reconciliation.TrackingId;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

@Repository
public class AuditStore {
    private final AuditStoreMapper mapper;
    private final ObservationRegistry observations;
    private final com.example.freightaudit.security.IdentityDirectory identity;
    public AuditStore(AuditStoreMapper mapper,ObservationRegistry observations,
            com.example.freightaudit.security.IdentityDirectory identity) {
        this.mapper=mapper;this.observations=observations;this.identity=identity;
    }
    /** 已解析租户优先（请求/事务/后台绑定）；否则向 identity 复核当前会话，绝不回退本地身份表。 */
    public String space() {
        var bound=com.example.freightaudit.security.IdentityContext.current();
        if(bound!=null&&!bound.space().isBlank())return bound.space();
        if(workerSpace.get()!=null)return workerSpace.get();
        var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if(auth==null||!auth.isAuthenticated()||auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
            throw new org.springframework.security.access.AccessDeniedException("缺少工作空间");
        var organization=auth.getDetails() instanceof com.example.freightaudit.security.SecurityConfiguration.Organization o?o:null;
        boolean personal=organization==null||organization.role()==null;
        return identity.resolve(auth.getName(),personal?"PERSONAL":"ORGANIZATION",
            personal?(organization==null?null:organization.space()):organization.space(),
            personal?null:organization.role()).space();
    }
    public <T> T scheduledSpace(String space,java.util.function.Supplier<T> action) {
        String prior=workerSpace.get();
        try {workerSpace.set(space);return com.example.freightaudit.security.TenantDataSource.inWorker(space,action);}
        finally {if(prior==null)workerSpace.remove();else workerSpace.set(prior);}
    }
    private final ThreadLocal<String> workerSpace=new ThreadLocal<>();
    public void requireRun(UUID run) {
        if(mapper.auditRequireRun(run,space()).isEmpty())throw new EmptyResultDataAccessException(1);
    }
    public void requireCase(UUID id) {
        requireRun(required(mapper.auditRequireCase(id)));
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
        mapper.auditInsertDataset(id,s(node,"name"),kind,sha,payload,actor,space());
        UUID actual=required(mapper.auditDatasetId(kind,sha,space()));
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
        return parse((String)one(mapper.auditDatasetBody(id,space())).get("body"));
    }
    public List<Map<String,Object>> datasets() {
        return mapper.auditDatasets(space());
    }
    public List<String> publishedTerms(String carrier,String contract,int divisor) {
        return mapper.auditPublishedTerms(space(),carrier,contract,divisor);
    }
    public void saveResult(UUID run,AuditResult result) {
        Observation.createNotStarted("audit.persist_result",observations).highCardinalityKeyValue("run.id",run.toString()).observe(()-> {
            mapper.auditSaveResult(run,result.trackingId(),result.currency(),result.status(),result.recoverable(),write(result));
        });
    }
    public void saveResults(UUID run,List<AuditResult> results) {
        Observation.createNotStarted("audit.persist_chunk",observations).highCardinalityKeyValue("run.id",run.toString()).observe(()->{
            var rows=new ArrayList<Map<String,Object>>(results.size());
            for(var result:results){
                var row=new LinkedHashMap<String,Object>();
                row.put("run",run);row.put("tracking",result.trackingId());row.put("currency",result.currency());
                row.put("status",result.status());row.put("recoverable",result.recoverable());row.put("body",write(result));
                rows.add(row);
            }
            for(int from=0;from<rows.size();from+=500)
                mapper.auditSaveResults(rows.subList(from,Math.min(from+500,rows.size())));
        });
    }
    public List<JsonNode> results(UUID run) {
        return mapper.auditResultBodies(run).stream().map(com.example.freightaudit.Json::parse).toList();
    }
    public JsonNode result(UUID run,String tracking) {
        return parse(required(mapper.auditResultBody(run,tracking)));
    }
    public List<Map<String,Object>> runs() { return mapper.auditRuns(space()); }
    public void recoveryEvent(String action,String run,Object detail) {
        mapper.auditRecoveryEvent(action,run,write(detail));
    }
    public void event(String actor,String action,String resource,Object detail) {
        mapper.auditEvent(actor,action,resource,write(detail),space());
    }
    static <T> T required(List<T> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    static <T> T one(List<T> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
}
