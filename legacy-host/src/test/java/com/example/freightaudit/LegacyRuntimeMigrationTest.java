package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import com.example.freightaudit.security.RuntimeDatabaseProvisioner;
import com.zaxxer.hikari.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(properties={"audit.identity.mode=embedded","spring.flyway.enabled=false","spring.batch.jdbc.initialize-schema=never","audit.model-key=","management.tracing.export.otlp.enabled=false"})
class LegacyRuntimeMigrationTest {
    static PostgreSQLContainer<?> pg;
    static HikariDataSource owner;
    static JdbcTemplate admin;
    static final UUID DATA=UUID.randomUUID(),RUN=UUID.randomUUID(),CASE=UUID.randomUUID(),DRAFT=UUID.randomUUID(),EXTRACTION=UUID.randomUUID();
    static final String PASSWORD="synthetic-legacy-password";
    static final byte[] ORIGINAL="%PDF-synthetic legacy binary".getBytes(StandardCharsets.UTF_8);
    @Autowired WebApplicationContext application;
    @Autowired JdbcTemplate runtime;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("legacy_runtime");pg.start();
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());owner=new HikariDataSource(config);
        admin=new JdbcTemplate(owner);
        Flyway.configure().dataSource(owner).target("8").load().migrate();
        admin.update("insert into app_user(username,password_hash,role,space) values('legacy_owner',?,'OWNER','user:legacy_owner')",new BCryptPasswordEncoder().encode(PASSWORD));
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'legacy synthetic','PARCEL',repeat('a',64),'{}','legacy_owner','user:legacy_owner')",DATA);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,completed_count) values(?,?,'COMPLETED','legacy-java-3',current_date,2)",RUN,DATA);
        for(String tracking:List.of("CN001","CN002")){
            var result=Json.object(Map.of("trackingId",tracking,"carrier","TEST","currency","CNY","status","ANOMALY_DETECTED","expected",60.48,
                "billed",69.60,"recoverable",9.12,"qualityIssues",List.of(),"findings",List.of(),"evidence",Map.of()));
            admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(? ,?,'CNY','ANOMALY_DETECTED',9.12,?::jsonb)",RUN,tracking,Json.write(result));
        }
        admin.update("insert into dispute_case(id,run_id,tracking_id,status,version,draft,approved_by) values(?,?,'CN001','DISPUTE_SENT',7,'legacy registered text','legacy_owner')",CASE,RUN);
        admin.update("insert into dispute_case(id,run_id,tracking_id,status,version,draft) values(?,?,'CN002','PENDING_REVIEW',3,'legacy pending text')",DRAFT,RUN);
        admin.update("insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,'user:legacy_owner','legacy-decision',8,1.12,'synthetic final receipt','legacy_owner')",CASE);
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,actor,note) values(?,'user:legacy_owner',?,'legacy-payment',5,'legacy_owner','synthetic payment')",UUID.randomUUID(),CASE);
        admin.update("insert into extraction(id,actor,filename,sha256,raw_bytes,raw_text,masked_text,status,space) values(?,'legacy_owner','legacy.pdf',repeat('a',64),?,'original legacy text','masked legacy text','FAILED','user:legacy_owner')",EXTRACTION,ORIGINAL);
        Flyway.configure().dataSource(owner).load().migrate();
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/batch/core/schema-postgresql.sql")).execute(owner);
        String runtimePassword=UUID.randomUUID().toString();
        ApplicationRunner provision=ReflectionTestUtils.invokeMethod(new RuntimeDatabaseProvisioner(),"grantRuntime",admin,true,"audit_runtime",runtimePassword);
        Objects.requireNonNull(provision).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,"audit_runtime");
        properties.add("spring.datasource.url",pg::getJdbcUrl);properties.add("spring.datasource.username",()->"audit_runtime");properties.add("spring.datasource.password",()->runtimePassword);
    }
    @AfterAll static void close(){if(owner!=null)owner.close();if(pg!=null)pg.stop();}
    @Test void migratedOwnerDownloadsOriginalAndContinuesExistingFinancialFacts() throws Exception {
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        assertFalse(runtime.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class));
        assertEquals(0,runtime.queryForObject("select count(*) from dataset",Integer.class));
        assertEquals("IN_PROGRESS",admin.queryForObject("select initial_state from legacy_case_mapping where case_id=?",String.class,CASE));
        assertEquals("PENDING_REVIEW",admin.queryForObject("select initial_state from legacy_case_mapping where case_id=?",String.class,DRAFT));
        assertEquals(3,admin.queryForObject("select original_version from legacy_case_mapping where case_id=?",Integer.class,DRAFT));
        assertEquals("legacy pending text",admin.queryForObject("select draft from dispute_case where id=?",String.class,DRAFT));
        assertNull(admin.queryForObject("select approved_by from dispute_case where id=?",String.class,DRAFT));
        assertEquals(0,admin.queryForObject("select audit_backfill_legacy_cases()",Integer.class));
        mvc.perform(get("/extractions/"+EXTRACTION+"/source").with(httpBasic("legacy_owner",PASSWORD))).andExpect(status().isOk()).andExpect(content().bytes(ORIGINAL));
        UUID document=admin.queryForObject("select id from source_document where extraction_id=?",UUID.class,EXTRACTION);
        var request=mvc.perform(get("/api/documents/"+document+"/source").with(httpBasic("legacy_owner",PASSWORD)))
            .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(request)).andExpect(status().isOk()).andExpect(content().bytes(ORIGINAL));
        mvc.perform(post("/api/recovery/"+CASE+"/payment").with(httpBasic("legacy_owner",PASSWORD)).with(csrf())
            .param("currency","CNY").param("reference","new-after-migration").param("amount","3").param("note","synthetic remaining payment"))
            .andExpect(status().isOk());
        UUID entry=admin.queryForObject("select id from refund_entry where reference='new-after-migration'",UUID.class);
        assertEquals(0,new java.math.BigDecimal("8").compareTo(admin.queryForObject("select paid from recovery_balance where id=?",java.math.BigDecimal.class,CASE)));
        mvc.perform(post("/api/recovery/"+CASE+"/payment").with(httpBasic("legacy_owner",PASSWORD)).with(csrf())
            .param("currency","CNY").param("reference","reverse-after-migration").param("amount","3").param("note","synthetic reversal").param("reverse",entry.toString()))
            .andExpect(status().isOk());
        assertEquals(0,new java.math.BigDecimal("3").compareTo(admin.queryForObject("select remaining from recovery_balance where id=?",java.math.BigDecimal.class,CASE)));
        assertArrayEquals(ORIGINAL,admin.queryForObject("select raw_bytes from extraction where id=?",byte[].class,EXTRACTION));
        assertEquals("legacy registered text",admin.queryForObject("select draft from dispute_case where id=?",String.class,CASE));
        assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update("update extraction set raw_bytes=decode('01','hex') where id=?",EXTRACTION));
        assertEquals(0,admin.queryForObject("select audit_backfill_legacy_cases()",Integer.class));
    }
    @Test void restrictedOwnerReadsOcrPagesAndFailuresCannotBecomeTariffs() throws Exception {
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=new BCryptPasswordEncoder().encode(PASSWORD);
        admin.update("insert into app_user(username,password_hash,role,space) values('page_owner',?,'OWNER','user:page_owner'),('page_other',?,'OWNER','user:page_other')",hash,hash);
        byte[] pdf=DocumentParserTest.mixedPdf();
        var request=multipart("/api/tariffs/extract-file").file(new org.springframework.mock.web.MockMultipartFile("file","mixed.pdf","application/pdf",pdf));
        var upload=mvc.perform(request.with(httpBasic("page_owner",PASSWORD)).with(csrf())).andExpect(status().isOk())
            .andExpect(jsonPath("$.processingStatus").value("READY")).andReturn();
        UUID id=UUID.fromString(Json.s(Json.parse(upload.getResponse().getContentAsString()),"id"));
        String url="/api/tariffs/candidates/"+id;
        mvc.perform(get(url+"/pages").with(httpBasic("page_owner",PASSWORD))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].page_number").value(1)).andExpect(jsonPath("$[1].method").value("OCR"))
            .andExpect(jsonPath("$[1].text_content").value(org.hamcrest.Matchers.containsString("1200")));
        var image=mvc.perform(get(url+"/pages/2/image").with(httpBasic("page_owner",PASSWORD))).andExpect(request().asyncStarted()).andReturn();
        byte[] png=mvc.perform(asyncDispatch(image)).andExpect(status().isOk()).andExpect(content().contentType("image/png")).andReturn().getResponse().getContentAsByteArray();
        assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png)));
        assertArrayEquals(pdf,mvc.perform(get(url+"/source").with(httpBasic("page_owner",PASSWORD))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(get(url+"/pages").with(httpBasic("page_other",PASSWORD))).andExpect(status().isNotFound());
        mvc.perform(get(url+"/pages/2/image").with(httpBasic("page_other",PASSWORD))).andExpect(status().isNotFound());
        mvc.perform(get(url+"/pages")).andExpect(status().isUnauthorized());
        mvc.perform(get(url+"/pages").with(httpBasic("legacy_owner",PASSWORD))).andExpect(status().isNotFound());
        assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update("update tariff_candidate_page set text_content='changed' where candidate_id=?",id));
        // Damaged PDF retains its exact original but cannot become a valid draft.
        byte[] damaged="%PDF-damaged".getBytes(StandardCharsets.UTF_8);
        var failure=mvc.perform(multipart("/api/tariffs/extract-file").file(new org.springframework.mock.web.MockMultipartFile("file","damaged.pdf","application/pdf",damaged))
            .with(httpBasic("page_owner",PASSWORD)).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.processingStatus").value("FAILED")).andReturn();
        String failed=Json.s(Json.parse(failure.getResponse().getContentAsString()),"id");
        String terms="{\"carrier\":\"CN\",\"contract\":\"FAILED-DOC\",\"route\":\"CN-US\",\"service\":\"STANDARD_PARCEL\",\"currency\":\"CNY\","+
            "\"from\":\"2026-01-01\",\"through\":\"2026-12-31\",\"divisor\":5000,\"dimension_unit\":\"CM\",\"weight_unit\":\"G\","+
            "\"first_grams\":500,\"step_grams\":100,\"first_cents\":2800,\"step_cents\":400,"+
            "\"remote_authorized\":false,\"remote_condition\":\"\",\"remote_fee_cents\":0,\"peak_bps\":0,"+
            "\"peak_base\":\"WEIGHT_SUBTOTAL\",\"peak_billing_mode\":\"BUNDLED_IN_BASE\",\"rounding\":\"STEP_CEIL_HALF_UP\","+
            "\"candidate_id\":\""+failed+"\"}";
        mvc.perform(post("/api/tariffs").contentType("application/json").content(terms).with(httpBasic("page_owner",PASSWORD)).with(csrf())).andExpect(status().isNotFound());
        assertArrayEquals(damaged,mvc.perform(get("/api/tariffs/candidates/"+failed+"/source").with(httpBasic("page_owner",PASSWORD))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        // Reject the final audit after candidate, source reference and pages were inserted.
        int candidates=admin.queryForObject("select count(*) from tariff_candidate",Integer.class),pages=admin.queryForObject("select count(*) from tariff_candidate_page",Integer.class),sources=admin.queryForObject("select count(*) from source_document",Integer.class);
        admin.execute("revoke insert on audit_event from audit_runtime");
        try{mvc.perform(multipart("/api/tariffs/extract-file").file(new org.springframework.mock.web.MockMultipartFile("file","rollback.pdf","application/pdf",pdf))
            .with(httpBasic("page_owner",PASSWORD)).with(csrf())).andExpect(status().is5xxServerError());}
        finally{admin.execute("grant insert on audit_event to audit_runtime");}
        assertEquals(candidates,admin.queryForObject("select count(*) from tariff_candidate",Integer.class));
        assertEquals(pages,admin.queryForObject("select count(*) from tariff_candidate_page",Integer.class));
        assertEquals(sources,admin.queryForObject("select count(*) from source_document",Integer.class));
        admin.update("update app_user set enabled=false where username='page_owner'");
        mvc.perform(get(url+"/pages").with(httpBasic("page_owner",PASSWORD))).andExpect(status().isUnauthorized());
    }
}
