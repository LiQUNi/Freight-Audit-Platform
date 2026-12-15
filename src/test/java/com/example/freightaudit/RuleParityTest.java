package com.example.freightaudit;

import com.example.freightaudit.reconciliation.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RuleParityTest {
    @Test void upstreamParityReport() throws Exception {
        var dataset=Json.parse(Files.readString(Path.of("fixtures/upstream/dataset.json")));
        var expected=Json.rows(Json.parse(Files.readString(Path.of("fixtures/upstream/expected.json"))));
        var actual=new UpsAuditEngine().audit(dataset);
        List<Object> differences=new ArrayList<>();
        for(AuditResult result:actual) {
            JsonNode before=expected.stream().filter(r->Json.s(r,"tracking_id").equals(result.trackingId())).findFirst().orElseThrow();
            Map<String,Object> delta=new LinkedHashMap<>();
            compare(delta,"expected",Json.n(before,"expected_total_cost_usd"),result.expected());
            compare(delta,"billed",Json.n(before,"billed_total_all_lines_usd"),result.billed());
            compare(delta,"recoverable",Json.n(before,"total_recoverable_usd"),result.recoverable());
            if(!Json.s(before,"audit_status").equals(result.status())) delta.put("status",List.of(Json.s(before,"audit_status"),result.status()));
            if(!delta.isEmpty()) differences.add(Map.of("tracking",result.trackingId(),"differences",delta));
        }
        Files.createDirectories(Path.of("reports/parity"));
        Files.writeString(Path.of("reports/parity/upstream.json"),Json.write(Map.of("count",actual.size(),"differences",differences,"results",actual)));
        assertEquals(expected.size(),actual.size());
        assertEquals(List.of(Map.of("tracking","1Z9990000000000002","differences",
            Map.of("status",List.of("CLEAN","ANOMALY_DETECTED")))),differences,
            "仅允许燃油/基础费异常运单的已批准状态修正，其他字段或运单差异一律失败");
        var fuelOnly=actual.stream().filter(r->r.trackingId().equals("1Z9990000000000002")).findFirst().orElseThrow();
        assertTrue(fuelOnly.findings().stream().anyMatch(f->f.code().equals("BASE_RATE_OVERCHARGE")));
        for(var result:actual) assertEquals(0,result.recoverable().compareTo(result.findings().stream().map(AuditResult.Finding::amount).reduce(BigDecimal.ZERO,BigDecimal::add)));
        System.out.println("PARITY_DIFFERENCES="+Json.write(differences));
    }
    private void compare(Map<String,Object> differences,String name,BigDecimal before,BigDecimal after) {
        if(before.compareTo(after)!=0) differences.put(name,List.of(before,after));
    }
    @Test void parcelGroundTruth() throws Exception {
        var dataset=Json.parse(Files.readString(Path.of("fixtures/parcel/dataset.json")));
        var expected=Json.parse(Files.readString(Path.of("fixtures/parcel/expected.json")));
        var actual=new ParcelAuditEngine().audit(dataset);
        Map<String,JsonNode> checks=new HashMap<>();
        for(var result:actual) {
            for(var check:Json.rows(Json.object(result.evidence()).path("lineChecks"))) checks.put(Json.s(check,"lineId"),check);
        }
        int matched=0;
        for(var answer:expected.path("billedLines")) {
            String id=Json.s(answer,"lineId");
            if(Json.s(answer,"issueCode").equals("UNKNOWN_SHIPMENT")) {
                assertTrue(actual.stream().anyMatch(r->r.findings().stream().anyMatch(f->f.code().equals("UNKNOWN_SHIPMENT"))&&Json.rows(Json.object(r.evidence()).path("billedLines")).stream().anyMatch(l->Json.s(l,"lineId").equals(id))));
            } else {
                assertEquals(Json.s(answer,"issueCode"),Json.s(checks.get(id),"issueCode"),id);
                assertEquals(0,Json.n(answer,"expectedCents").compareTo(Json.n(checks.get(id),"expectedCents")),id);
            }
            matched++;
        }
        assertEquals(expected.path("billedLines").size(),matched);
        for(var missing:expected.path("missingCharges")){
            var result=actual.stream().filter(r->r.trackingId().equals(Json.s(missing,"trackingId"))).findFirst().orElseThrow();
            assertTrue(result.findings().stream().anyMatch(f->f.code().equals("MISSING_BASE_CHARGE")));
            var rate=Json.object(result.evidence()).path("rateRecord");
            assertEquals(Json.s(missing,"rateId"),Json.s(rate,"rateId"));
            var fees=Json.object(result.evidence()).path("lineChecks");
            var other=Json.rows(fees).stream().map(row->Json.n(row,"expectedCents")).reduce(BigDecimal.ZERO,BigDecimal::add);
            assertEquals(0,Json.n(missing,"expectedCents").compareTo(result.expected().movePointRight(2).subtract(other)));
        }
        assertEquals(expected.path("missingCharges").size(),actual.stream().flatMap(r->r.findings().stream()).filter(f->f.code().equals("MISSING_BASE_CHARGE")).count());
        Map<String,Integer> expectedCounts=new TreeMap<>(),actualCounts=new TreeMap<>();
        expected.path("billedLines").forEach(answer->expectedCounts.merge(Json.s(answer,"issueCode"),1,Integer::sum));
        expected.path("missingCharges").forEach(answer->expectedCounts.merge(Json.s(answer,"issueCode"),1,Integer::sum));
        checks.values().forEach(check->actualCounts.merge(Json.s(check,"issueCode"),1,Integer::sum));
        actual.stream().flatMap(result->result.findings().stream()).filter(f->Set.of("UNKNOWN_SHIPMENT","MISSING_BASE_CHARGE").contains(f.code())).forEach(f->actualCounts.merge(f.code(),1,Integer::sum));
        assertEquals(expectedCounts,actualCounts);
        Map<String,Object> metrics=new TreeMap<>();
        Map<String,String> truth=new HashMap<>(),prediction=new HashMap<>();
        expected.path("billedLines").forEach(r->truth.put("line:"+Json.s(r,"lineId"),Json.s(r,"issueCode")));
        expected.path("missingCharges").forEach(r->truth.put("missing:"+Json.s(r,"trackingId"),Json.s(r,"issueCode")));
        checks.forEach((id,r)->prediction.put("line:"+id,Json.s(r,"issueCode")));
        for(var result:actual) for(var finding:result.findings()) {
            if(finding.code().equals("MISSING_BASE_CHARGE")) prediction.put("missing:"+result.trackingId(),finding.code());
            if(finding.code().equals("UNKNOWN_SHIPMENT")) for(var line:Json.rows(Json.object(result.evidence()).path("billedLines")))
                prediction.put("line:"+Json.s(line,"lineId"),finding.code());
        }
        Set<String> identities=new HashSet<>(truth.keySet());identities.addAll(prediction.keySet());
        for(var code:expectedCounts.keySet()) {
            long tp=identities.stream().filter(id->code.equals(truth.get(id))&&code.equals(prediction.get(id))).count();
            long fp=identities.stream().filter(id->!code.equals(truth.get(id))&&code.equals(prediction.get(id))).count();
            long fn=identities.stream().filter(id->code.equals(truth.get(id))&&!code.equals(prediction.get(id))).count();
            metrics.put(code,Map.of("support",tp+fn,"truePositives",tp,"falsePositives",fp,"falseNegatives",fn,
                "precision",tp+fp==0?0.0:(double)tp/(tp+fp),"recall",tp+fn==0?0.0:(double)tp/(tp+fn)));
        }
        Files.createDirectories(Path.of("reports/eval"));
        Files.writeString(Path.of("reports/eval/parcel.json"),Json.write(Map.of("source","synthetic fixtures, repeated scenario families, not independent business validation","billedLinesVerified",matched,"shipments",actual.size(),"missingChargesVerified",expected.path("missingCharges").size(),"modelEvaluation","NOT_RUN","perClass",metrics)));
    }
}
