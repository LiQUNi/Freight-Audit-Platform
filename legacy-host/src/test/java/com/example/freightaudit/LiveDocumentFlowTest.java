package com.example.freightaudit;

import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.batch.AuditBatch;
import java.nio.file.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@EnabledIfEnvironmentVariable(named="AUDIT_LIVE_AUTHORIZED",matches="true")
@SpringBootTest(properties={"audit.identity.mode=embedded","spring.flyway.enabled=true","spring.batch.jdbc.initialize-schema=always","audit.database-allow-owner=true","audit.model-key=${DEEPSEEK_API_KEY:}","management.tracing.export.otlp.enabled=false"})
@WithMockUser(username="live_owner",roles="OWNER")
class LiveDocumentFlowTest {
    static PostgreSQLContainer<?> postgres;
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        postgres=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("live_document_test");postgres.start();
        r.add("spring.datasource.url",postgres::getJdbcUrl);r.add("spring.datasource.username",postgres::getUsername);r.add("spring.datasource.password",postgres::getPassword);
    }
    @Autowired AuditStore store;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @Autowired AuditBatch batch;
    @Autowired JobOperator operator;
    @Autowired Job job;
    @Test void ordinaryOwnerPdfToDisputeAndRefund() throws Exception {
        jdbc.update("insert into app_user(username,password_hash,role,space) values('live_owner','not-used','OWNER','user:live_owner')");
        var mvc=MockMvcBuilders.webAppContextSetup(context).defaultRequest(get("/").with(
            org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("live_owner").roles("OWNER"))).apply(springSecurity()).build();
        var input=Json.object(Json.parse(Files.readString(Path.of("fixtures/upstream/dataset.json"))));
        var tables=input.withObject("/tables");var scans=tables.putArray("raw_wms_package_scans");
        var original=Json.parse(Files.readString(Path.of("fixtures/upstream/dataset.json"))).at("/tables/raw_wms_package_scans/0");
        scans.add(original);tables.putArray("raw_edi_ups_invoices");tables.putArray("raw_portal_extracted_invoices");tables.putArray("raw_carrier_accessorial_charges");
        UUID dataset=store.importDataset(Json.write(input),"live_owner");
        byte[] bytes;
        try(var doc=new PDDocument();var out=new java.io.ByteArrayOutputStream()){
            var page=new PDPage();doc.addPage(page);
            try(var stream=new PDPageContentStream(doc,page)){
                stream.beginText();stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);stream.newLineAtOffset(30,730);stream.setLeading(18);
                for(String line:"UPS Invoice LIVE-FLOW Date: 2026-02-10\nTracking Number: 1Z9990000000000001\nWeight: 2 lbs\nBase: $60.00\nFuel: $0.00\nTax: $0.00\nTotal: $60.00".split("\n")){stream.showText(line);stream.newLine();}
                stream.endText();
            }
            doc.save(out);bytes=out.toByteArray();
        }
        Path output=Path.of("reports/acceptance/live-flow");Files.createDirectories(output);Files.write(output.resolve("invoice.pdf"),bytes);
        var session=new org.springframework.mock.web.MockHttpSession();
        long begin=System.nanoTime();
        var extracted=mvc.perform(multipart("/extract").file(new org.springframework.mock.web.MockMultipartFile("file","live.pdf","application/pdf",bytes)).session(session).with(csrf()))
            .andExpect(status().isOk()).andReturn();
        UUID extraction=(UUID)extracted.getModelAndView().getModel().get("extractionId");
        mvc.perform(post("/extract/"+extraction+"/ingest").session(session).with(csrf()).param("datasetId",dataset.toString())).andExpect(status().is3xxRedirection());
        UUID version=jdbc.queryForObject("select (detail->>'datasetId')::uuid from audit_event where action='INGEST_EXTRACTION' and resource_id=?",UUID.class,extraction.toString());
        var queued=mvc.perform(post("/runs").session(session).with(csrf()).param("datasetId",version.toString())).andExpect(status().is3xxRedirection()).andReturn();
        UUID run=UUID.fromString(queued.getResponse().getHeader("Location").split("run=")[1]);
        for(int i=0;i<100;i++){
            if("COMPLETED".equals(jdbc.queryForObject("select status from audit_run where id=?",String.class,run)))break;
            Thread.sleep(100);
        }
        var rows=mvc.perform(get("/api/results/"+run).session(session)).andExpect(status().isOk()).andReturn();
        var result=Json.parse(rows.getResponse().getContentAsString()).get(0);
        assertEquals(0,new java.math.BigDecimal("60").compareTo(Json.n(result,"billed")));
        assertEquals(0,new java.math.BigDecimal("24.20").compareTo(Json.n(result,"expected")));
        mvc.perform(post("/cases/open").session(session).with(csrf()).param("run",run.toString()).param("tracking","1Z9990000000000001")).andExpect(status().is3xxRedirection());
        UUID caseId=jdbc.queryForObject("select id from dispute_case where run_id=?",UUID.class,run);
        Thread.sleep(5100); // Exercise the same public per-session model cooldown.
        mvc.perform(post("/cases/"+caseId+"/generate").session(session).with(csrf())).andExpect(status().is3xxRedirection());
        long revision=jdbc.queryForObject("select version from dispute_case where id=?",Long.class,caseId);
        var letter=mvc.perform(get("/cases/"+caseId+"/download")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(letter.isBlank());Files.writeString(output.resolve("letter.txt"),letter);
        mvc.perform(post("/cases/"+caseId+"/submit").session(session).with(csrf()).param("version",""+revision)).andExpect(status().is3xxRedirection());
        mvc.perform(post("/api/recovery/"+caseId+"/decision").session(session).with(csrf()).param("currency","USD").param("reference","LIVE-RECEIPT").param("amount","8").param("note","synthetic acceptance")).andExpect(status().isOk());
        for(String amount:List.of("5","3"))mvc.perform(post("/api/recovery/"+caseId+"/payment").session(session).with(csrf())
            .param("currency","USD").param("reference","LIVE-P-"+amount).param("amount",amount).param("note","synthetic settlement")).andExpect(status().isOk());
        var balance=jdbc.queryForMap("select requested,accepted,rejected,paid,remaining,currency from recovery_balance where id=?",caseId);
        assertEquals(0,((java.math.BigDecimal)balance.get("remaining")).signum());
        Files.writeString(output.resolve("result.json"),Json.write(Map.of("status","PASS","account","ordinary OWNER","modelCalls",2,"elapsedMillis",(System.nanoTime()-begin)/1_000_000,"invoiceResult",result,"balance",balance,"tracking","1Z9990000000000001","synthetic",true)));
    }
}
