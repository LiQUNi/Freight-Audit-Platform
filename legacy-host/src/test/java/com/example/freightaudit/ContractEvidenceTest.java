package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.*;
import com.example.freightaudit.contract.ContractFieldEvidence.*;
import com.example.freightaudit.ingestion.AuditStore;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class ContractEvidenceTest {
    static String payload(){return """
        {"carrier":"CN","contract":"EVIDENCE","route":"CN-US","service":"STANDARD_PARCEL","currency":"CNY",
         "from":"2026-01-01","through":"2026-12-31","divisor":5000,"dimensionUnit":"CM","weightUnit":"G",
         "firstGrams":500,"stepGrams":100,"firstCents":2800,"stepCents":400,
         "remoteAuthorized":true,"remoteCondition":"合同约定偏远地区在交运时已确认授权方可收取","remoteFeeCents":1200,
         "peakBps":800,"peakBase":"WEIGHT_SUBTOTAL","peakBillingMode":"BUNDLED_IN_BASE","rounding":"STEP_CEIL_HALF_UP"}
        """;}
    static List<Item> manual(){return ContractFieldEvidence.FIELDS.stream().map(f->new Item(f,"MANUAL",1,List.of(),"人工查看合成原件后补录并逐项确认")).toList();}
    static List<Map<String,Object>> onePage(String text){return List.of(Map.of("page_number",1,"anchors",write(List.of(Map.of("id","p1-t1","text",text,"x",5,"y",5,"width",30,"height",20)))));}
    static List<Item> source(String field){var result=new ArrayList<>(manual());result.set(ContractFieldEvidence.FIELDS.indexOf(field),new Item(field,"SOURCE",1,List.of("p1-t1"),""));return result;}

    @Test void literalSupportRequiresUnitsAndExactValueRatherThanSubstring(){
        var terms=parse(payload());int firstCents=ContractFieldEvidence.FIELDS.indexOf("firstCents");
        for(String quote:List.of("首重28元","首重 28.00 CNY","首重 2800 分"))
            assertEquals("2800",ContractFieldEvidence.validate(terms,source("firstCents"),onePage(quote)).get(firstCents).get("value"));
        for(String quote:List.of("首重280元","首重2800元","首重 2800","-28元","−28元","- 28元","128元","2800 kg","1,2800分"))
            assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,source("firstCents"),onePage(quote)),quote);
        ContractFieldEvidence.validate(terms,source("firstGrams"),onePage("首重 0.5 kg"));
        ContractFieldEvidence.validate(terms,source("stepGrams"),onePage("续重100克"));
        ContractFieldEvidence.validate(terms,source("peakBps"),onePage("旺季 8%"));
        ContractFieldEvidence.validate(terms,source("peakBase"),onePage("旺季费按重量基础费计算"));
        ContractFieldEvidence.validate(terms,source("peakBillingMode"),onePage("旺季费并入基础费"));
        ContractFieldEvidence.validate(terms,source("rounding"),onePage("续重步数向上取整"));
        ContractFieldEvidence.validate(terms,source("from"),onePage("2026年1月1日至2026年12月31日"));
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,source("from"),onePage("2026-01-10")));
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,source("carrier"),onePage("CNEXT")));
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,manual().subList(0,20),onePage("test")));
        var duplicate=new ArrayList<>(manual());duplicate.set(1,duplicate.getFirst());
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,duplicate,onePage("test")));
        var noField=new ArrayList<>(manual());noField.set(0,new Item(null,"MANUAL",1,List.of(),"人工查看原件并确认当前字段"));
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,noField,onePage("test")));
        var missingReason=new ArrayList<>(manual());missingReason.set(0,new Item("carrier","MANUAL",1,List.of(),"确认"));
        assertThrows(IllegalArgumentException.class,()->ContractFieldEvidence.validate(terms,missingReason,onePage("test")));
    }

    @Test void postgresRestrictedReviewIsImmutableTenantBoundAndAtomicWithPublication() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_contract_evidence")){
            pg.start();Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);String password=UUID.randomUUID().toString();
                admin.execute("create role evidence_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to evidence_runtime");
                admin.execute("grant select,insert,update,delete on tariff_version,tariff_candidate,tariff_candidate_page,tariff_field_review,source_document,audit_event,tariff_rate_attachment,tariff_rate_row,tariff_rate_mapping,tariff_version_attachment to evidence_runtime");
                admin.execute("grant usage,select on all sequences in schema public to evidence_runtime");
                admin.execute("grant execute on all functions in schema public to evidence_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                try(var runtime=pool(pg,"evidence_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
                    var m=TestMappers.legacy(scoped);
                    var repo=new ContractRepository(m.contractWrites(),m.rateAttachments(),tx,TestMappers.contracts(scoped),new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),tx,null,null,false),null);login("alice");var alice=access.current();
                    byte[] pdf=evidencePdf();UUID candidate;
                    try(var parsed=new DocumentParser().parse(pdf)){
                        assertEquals("READY",parsed.status);
                        candidate=repo.candidate(alice,AuditStore.hash(pdf),parsed.text(),Map.of(),"manual","source-1",pdf,"synthetic.pdf",parsed);
                    }
                    var terms=ContractTerms.require(parse(payload())).withCandidate(candidate);
                    UUID version=repo.draft(alice,UUID.randomUUID(),terms,write(terms.toJson()));
                    assertThrows(IllegalArgumentException.class,()->repo.publish(alice,version));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(alice,()->jdbc.update("update tariff_version set published_at=now() where id=?",version)));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(alice,()->jdbc.update("update tariff_version set evidence_required=false where id=?",version)));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(alice,()->jdbc.update("update tariff_version set candidate_id=null where id=?",version)));
                    var details=repo.reviewDetails(alice,version);String hash=details.get("termsHash").toString();int firstCentsIndex=ContractFieldEvidence.FIELDS.indexOf("firstCents");
                    var supported=new ArrayList<>(manual());supported.set(firstCentsIndex,new Item("firstCents","SOURCE",1,List.of("p1-t2"),""));
                    var request=new Review(hash,supported,true);
                    assertThrows(ConcurrentModificationException.class,()->repo.review(alice,version,new Review("old",manual(),true)));
                    assertThrows(IllegalArgumentException.class,()->repo.review(alice,version,new Review(hash,manual(),false)));
                    var forged=new ArrayList<>(manual());forged.set(0,new Item("carrier","SOURCE",1,List.of("not-an-anchor"),""));
                    assertThrows(IllegalArgumentException.class,()->repo.review(alice,version,new Review(hash,forged,true)));
                    forged.set(0,new Item("carrier","SOURCE",30,List.of(),""));
                    assertThrows(IllegalArgumentException.class,()->repo.review(alice,version,new Review(hash,forged,true)));
                    // A syntactically valid source reference cannot support 2800 cents without a currency unit.
                    var refs=new ArrayList<>(manual());refs.set(firstCentsIndex,new Item("firstCents","SOURCE",1,List.of("p1-t1"),""));
                    assertThrows(IllegalArgumentException.class,()->repo.review(alice,version,new Review(hash,refs,true)));
                    admin.execute("revoke insert on audit_event from evidence_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repo.review(alice,version,request));
                    assertEquals(0,admin.queryForObject("select count(*) from tariff_field_review",Integer.class));
                    admin.execute("grant insert on audit_event to evidence_runtime");
                    UUID review=repo.review(alice,version,request);
                    var checked=parse(admin.queryForObject("select items::text from tariff_field_review where id=?",String.class,review));
                    assertEquals("SOURCE",s(checked.get(firstCentsIndex),"mode"));assertEquals("FIRST RATE 28.00 CNY",s(checked.get(firstCentsIndex),"quote"));
                    assertTrue(checked.get(firstCentsIndex).path("anchors").get(0).path("width").asDouble()>0);
                    assertEquals(1,repo.reviewDetails(alice,version).get("reviews") instanceof List<?> list?list.size():-1);
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(alice,()->jdbc.update("delete from tariff_field_review where id=?",review)));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(alice,()->jdbc.update("update tariff_version set terms='{}'::jsonb where id=?",version)));
                    login("bob");var bob=access.current();
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->repo.reviewDetails(bob,version));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->repo.review(bob,version,request));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.review(alice,version,request));
                    assertEquals(0,tx.read(bob,()->jdbc.queryForObject("select count(*) from tariff_field_review",Integer.class)));
                    login("alice");repo.submit(alice,version);repo.approve(alice,version);
                    admin.execute("revoke insert on audit_event from evidence_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repo.publish(alice,version));
                    assertNull(admin.queryForObject("select published_at from tariff_version where id=?",Object.class,version));
                    admin.execute("grant insert on audit_event to evidence_runtime");
                    var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
                    try{
                        var codes=executor.invokeAll(List.of(()->{try{repo.publish(alice,version);return "OK";}catch(IllegalArgumentException e){return "REJECT";}},
                            ()->{try{repo.publish(alice,version);return "OK";}catch(IllegalArgumentException e){return "REJECT";}}));
                        var results=new HashSet<Object>();for(var code:codes)results.add(code.get());assertEquals(Set.of("OK","REJECT"),results);
                    }finally{executor.shutdownNow();}
                    assertThrows(IllegalArgumentException.class,()->repo.review(alice,version,request));
                    assertEquals(1,admin.queryForObject("select count(*) from audit_event where action='TARIFF_PUBLISH' and resource_id=?",Integer.class,version.toString()));
                    admin.update("update app_user set enabled=false where username='alice'");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.reviewDetails(alice,version));
                    SecurityContextHolder.clearContext();assertEquals(0,jdbc.queryForObject("select count(*) from tariff_field_review",Integer.class));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    static byte[] evidencePdf() throws Exception {
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(DocumentParserTest.mixedPdf())){
            try(var content=new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf,pdf.getPage(0),org.apache.pdfbox.pdmodel.PDPageContentStream.AppendMode.APPEND,true)){
                content.beginText();content.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA),18);
                content.newLineAtOffset(40,650);content.showText("FIRST RATE 28.00 CNY");content.endText();
            }
            var output=new java.io.ByteArrayOutputStream();pdf.save(output);
            Path destination=Path.of("reports/r4/RESUME5-20261215/synthetic-evidence.pdf");Files.createDirectories(destination.getParent());Files.write(destination,output.toByteArray());
            return output.toByteArray();
        }
    }
    static void login(String user){SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));}
    static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){var c=new HikariConfig();c.setJdbcUrl(pg.getJdbcUrl());c.setUsername(user);c.setPassword(password);c.setMaximumPoolSize(2);c.setMinimumIdle(0);return new HikariDataSource(c);}
}
