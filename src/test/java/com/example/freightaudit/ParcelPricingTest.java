package com.example.freightaudit;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.reconciliation.ParcelAuditEngine;
import java.nio.file.*;
import java.math.*;

class ParcelPricingTest {
    @Test void datesWeightAndPeak() throws Exception {
        var c=Json.parse(Files.readString(Path.of("fixtures/v3/case.json")));
        var answers=Json.parse(Files.readString(Path.of("fixtures/v3/expected.json")));
        var data=Json.MAPPER.createObjectNode();
        var contract=data.putObject("contract").put("volumetricDivisorCm3PerKg",5000).put("billingIncrementGrams",500);
        var rates=contract.putArray("rates");
        for(String key:new String[]{"old","current"}){
            rates.addObject().put("rateId",key).put("from",key.equals("old")?"2026-01-01":"2026-10-16")
                .put("through",key.equals("old")?"2026-10-15":"2026-12-31")
                .put("firstGrams",500).put("stepGrams",100).put("firstCents",c.path(key).get("firstCents").asInt())
                .put("stepCents",400).put("peakBps",800);
        }
        var item=data.putArray("shipments").addObject().put("trackingId","CN001").put("scaleGrams",620)
            .put("lengthCm",30).put("widthCm",20).put("heightCm",10);
        var line=data.putArray("statements").addObject().putArray("lines").addObject().put("lineId","L1")
            .put("trackingId","CN001").put("chargeCode","BASE").put("amountCents",6960).put("reportedGrams",1200);
        var engine=new ParcelAuditEngine();
        item.put("shipDate","2026-10-15");
        assertEquals(answers.get("oldCents").asInt(),engine.audit(data).getFirst().expected().movePointRight(2).intValueExact());
        item.put("shipDate","2026-10-16");
        var result=engine.audit(data).getFirst();
        assertEquals(answers.get("currentCents").asInt(),result.expected().movePointRight(2).intValueExact());
        assertEquals(answers.get("difference").asInt(),result.recoverable().movePointRight(2).intValueExact());
        var lines=(com.fasterxml.jackson.databind.node.ArrayNode)data.at("/statements/0/lines");
        lines.addObject().put("trackingId","CN001").put("lineId","L2").put("chargeCode","CREDIT:L1").put("amountCents",-1000);
        lines.addObject().put("trackingId","CN001").put("lineId","L3").put("chargeCode","SUPPLEMENT:L1").put("amountCents",88);
        assertEquals(0,engine.audit(data).getFirst().recoverable().signum());
        ((com.fasterxml.jackson.databind.node.ObjectNode)lines.get(1)).put("chargeCode","CREDIT:unknown");
        assertFalse(engine.audit(data).getFirst().qualityIssues().isEmpty());
        lines.remove(2);lines.remove(1);
        for(int grams:new int[]{499,500,501,600,601}){
            item.put("scaleGrams",grams).put("lengthCm",1);
            assertEquals(grams<=500?3024:grams<=600?3456:3888,engine.audit(data).getFirst().expected().movePointRight(2).intValueExact());
        }
        item.put("shipDate","2026-12-31");
        assertNotNull(engine.audit(data).getFirst().expected());
        item.put("shipDate","2027-01-01");
        var missing=engine.audit(data).getFirst();
        assertEquals("UNRATEABLE_NO_TARIFF_MATCH",missing.status());assertNull(missing.expected());assertNull(missing.recoverable());
        item.put("shipDate","2025-12-31");
        assertNull(engine.audit(data).getFirst().expected());
        item.put("shipDate","2026-10-16");rates.add(rates.get(1).deepCopy());
        assertFalse(engine.audit(data).getFirst().qualityIssues().isEmpty());
    }
}
