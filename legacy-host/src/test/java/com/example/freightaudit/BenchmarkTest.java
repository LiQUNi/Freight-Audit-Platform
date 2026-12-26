package com.example.freightaudit;

import com.example.freightaudit.reconciliation.ParcelAuditEngine;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="audit.performance",matches="true")
class BenchmarkTest {
    @Test void batchRuleThroughput() throws Exception {
        var original=Json.parse(Files.readString(Path.of("fixtures/parcel/dataset.json")));
        var engine=new ParcelAuditEngine();
        for(int i=0;i<3;i++) engine.audit(original);
        List<Object> reports=new ArrayList<>();
        for(int count:List.of(1000,10000,100000)) {
            var dataset=Json.object(original);var shipments=Json.MAPPER.createArrayNode();var statement=Json.MAPPER.createObjectNode();
            var lines=Json.MAPPER.createArrayNode();statement.set("lines",lines);dataset.set("statements",Json.MAPPER.createArrayNode().add(statement));
            dataset.set("shipments",shipments);
            var templates=Json.rows(original.path("shipments"));
            Map<String,List<com.fasterxml.jackson.databind.JsonNode>> byTracking=new HashMap<>();
            original.path("statements").forEach(st->st.path("lines").forEach(line->byTracking.computeIfAbsent(Json.s(line,"trackingId"),k->new ArrayList<>()).add(line)));
            for(int i=0;i<count;i++) {
                var base=templates.get(i%templates.size());var shipment=Json.object(base);String id="PERF-"+count+"-"+i;
                shipment.put("trackingId",id);shipments.add(shipment);
                for(var template:byTracking.getOrDefault(Json.s(base,"trackingId"),List.of())) {
                    var line=Json.object(template);line.put("trackingId",id);line.put("lineId",id+"-"+lines.size());lines.add(line);
                }
            }
            List<Double> seconds=new ArrayList<>();
            int errors=0;
            for(int repeat=0;repeat<3;repeat++) {
                long start=System.nanoTime();
                var output=engine.audit(dataset);
                seconds.add((System.nanoTime()-start)/1e9);
                assertEquals(count,output.size());
                for(var result:output) {
                    var sum=result.findings().stream().map(f->f.amount()).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
                    if(sum.compareTo(result.recoverable())!=0) errors++;
                }
            }
            var sorted=seconds.stream().sorted().toList();
            reports.add(Map.of("shipments",count,"billLines",lines.size(),"batchSeconds",seconds,"medianRowsPerSecond",count/sorted.get(1),"amountInvariantErrors",errors));
            assertEquals(0,errors);
        }
        Files.createDirectories(Path.of("reports/performance"));
        Files.writeString(Path.of("reports/performance/rules.json"),Json.write(Map.of("java",System.getProperty("java.version"),"os",System.getProperty("os.name"),"processors",Runtime.getRuntime().availableProcessors(),"maxHeapBytes",Runtime.getRuntime().maxMemory(),"concurrency",1,"warmupBatches",3,"scope","in-process deterministic rules, excludes upload/database/model","results",reports)));
    }
}
