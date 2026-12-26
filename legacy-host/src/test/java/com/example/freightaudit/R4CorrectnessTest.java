package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.ingestion.PrivacyMasker;
import com.example.freightaudit.reconciliation.ParcelAuditEngine;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;

class R4CorrectnessTest {
    static ObjectNode input() {
        var data=Json.MAPPER.createObjectNode();
        data.put("kind","PARCEL").put("name","R4 synthetic counterexample");
        var contract=data.putObject("contract").put("carrierId","TEST").put("currency","CNY")
            .put("volumetricDivisorCm3PerKg",5000).put("billingIncrementGrams",500);
        contract.putArray("rates").addObject().put("rateId","R1").put("from","2026-01-01").put("through","2026-12-31")
            .put("first500gCents",1000).put("eachExtra500gCents",1000).put("remoteFeeCents",1200);
        data.putArray("shipments").addObject().put("trackingId","CN001").put("shipDate","2026-10-01")
            .put("scaleGrams",500).put("lengthCm",1).put("widthCm",1).put("heightCm",1)
            .put("remoteAreaAuthorized",true).put("status","HANDED_OVER");
        line(data,"A","L1","BASE",1000);
        return data;
    }
    static void line(ObjectNode data,String statement,String id,String code,int cents) {
        var statements=data.withArray("statements");
        var st=statements.addObject().put("statementId",statement);
        st.putArray("lines").addObject().put("statementId",statement).put("lineId",id).put("trackingId","CN001")
            .put("chargeCode",code).put("amountCents",cents).put("reportedGrams",500);
    }
    @Test void authorizedRemoteStillComparesAmount() {
        var data=input();line(data,"A","L2","REMOTE",5000);
        var r=new ParcelAuditEngine().audit(data).getFirst();
        assertEquals(0,new java.math.BigDecimal("22").compareTo(r.expected()));
        assertEquals(0,new java.math.BigDecimal("60").compareTo(r.billed()));
        assertEquals(0,new java.math.BigDecimal("38").compareTo(r.recoverable()));
        assertNotEquals("CLEAN",r.status());assertTrue(r.qualityIssues().isEmpty());
    }
    @Test void anotherStatementCannotCreateAnotherObligation() {
        var data=input();line(data,"B","L2","BASE",1000);
        var r=new ParcelAuditEngine().audit(data).getFirst();
        assertEquals(0,new java.math.BigDecimal("10").compareTo(r.expected()));
        assertNotEquals("CLEAN",r.status());assertFalse(r.qualityIssues().isEmpty());
        assertEquals(0,r.recoverable().signum(),"Unconfirmed duplicate is not eligible");
    }
    @Test void identifiersNormalizeWithoutMutatingSource() {
        var data=input();((ObjectNode)data.at("/shipments/0")).put("trackingId"," cn001 ");
        var results=new ParcelAuditEngine().audit(data);
        assertEquals(1,results.size());assertEquals("CN001",results.getFirst().trackingId());
        assertEquals(" cn001 ",data.at("/shipments/0/trackingId").asText());
        data.withArray("shipments").add(data.at("/shipments/0").deepCopy());
        assertThrows(IllegalArgumentException.class,()->new ParcelAuditEngine().audit(data));
    }
    @Test void trackingLineDoesNotProtectOtherText() throws Exception {
        var masker=new PrivacyMasker("tools/en-ner-person.bin");
        var raw="Tracking Number: CN001 alice@example.test +1 415 555 2671 John Smith\nBase: 10.00";
        var safe=masker.mask(raw).text();
        assertTrue(safe.contains("CN001"));
        for(String pii:new String[]{"alice@example.test","415 555 2671","John Smith"})assertFalse(safe.contains(pii),pii);
        assertTrue(masker.mask("Tracking Number: 1234567890\nBase: 10.00").text().contains("1234567890"));
    }
    @Test void randomizedPrivacyPlaceholdersAlwaysRestoreOnlyTheIdentifiers() throws Exception {
        var masker=new PrivacyMasker("tools/en-ner-person.bin");
        for(int attempt=0;attempt<200;attempt++){
            String safe=masker.mask("Tracking Number: CN001 alice@example.test +1 415 555 2671 John Smith\n"
                +"Waybill: 1234567890\n运单号： AbC-123\nContact: John Smith alice@example.test\nBase: 10.00").text();
            for(String id:new String[]{"CN001","1234567890","AbC-123"})assertTrue(safe.contains(id),"identifier "+id+" lost on attempt "+attempt);
            for(String pii:new String[]{"alice@example.test","415 555 2671","John Smith"})assertFalse(safe.contains(pii),pii);
            assertFalse(safe.contains("ZXQ"),"Internal placeholders must never reach a model");
        }
    }
}
